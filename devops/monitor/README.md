# Monitor

Resource use of every cluster node: CPU and memory of each process, network of each container and
the totals of the node, including the supporting processes (Consul, Nginx, consul-template, the
broker) and the monitor itself. The comparative benchmark (M5) and the fault tests read these files
for the "resource use per node" of each run (`documents/cluster.md`, section 12).

## Use

After `mvn clean verify` and `./devops/builds/build-images.sh`, on each node, with the same run id
on every node:

```bash
./devops/monitor/monitor-up.sh n1 20261215-1730_design-a_3nodes_r1   # .\devops\monitor\monitor-up.ps1 n1 <run id>
#   ... run the experiment ...
./devops/monitor/monitor-down.sh n1                                  # .\devops\monitor\monitor-down.ps1 n1
```

Without a run id, `<UTC time>_resources` is used. `MONITOR_INTERVAL` (PowerShell: `-Interval`) sets
the seconds between readings, 1 by default; `IMAGE_TAG` the image, `latest` by default. Each node
writes into its own clone; gather the files of every node into one `benchmarks/results/<run id>/`.

The monitor is the `thescratchers/monitor` image (`node-monitor.jar`), started as the container
`ts-monitor-<node>` with the node's process namespace (`--pid host`, `--cgroupns host`) and the
Docker socket, read only, to name the containers. It needs nothing else on the node and keeps running
while workers are stopped, killed or restarted.

## Files

In `benchmarks/results/<run id>/`:

| File | Content |
|---|---|
| `resources-<node>.csv` | One row per process, container and node every interval, written while the monitor runs |
| `resources-summary-<node>.csv` | Mean, p95 and maximum of every series, written when the monitor stops |
| `monitor-<node>.txt` | Run id, interval, commit, logical processors, memory and kernel of the node |

`resources-<node>.csv`:

| Column | Meaning |
|---|---|
| `time_ms` | Wall-clock time (Unix ms) at the end of the interval, to align with the load client and the other nodes |
| `elapsed_s`, `interval_s` | Seconds since the first reading, and the measured length of this interval |
| `scope` | `process`, `container` or `node` |
| `container` | Container name, e.g. `ts-a-n1-w1-worker-1`, `ts-a-n1-w1-gateway-1`, `ts-monitor-n1` |
| `process` | `crawler`, `indexer`, `search`, `broker`, `monitor`, `consul`, `nginx`, `consul-template`, … |
| `pids` | Processes in the row (Nginx has one per worker); 0 for the node |
| `cpu_percent` | CPU used during the interval; 100 = one fully busy core (as in `client-resources.csv`) |
| `mem_mb` | Resident memory (RSS) at the end of the interval; for the node, memory in use (total − available) |
| `net_rx_kb`, `net_tx_kb` | KiB received and sent during the interval, for containers and the node only |

Every row of one interval has the same `time_ms`. A process or container that appeared during the
interval (a restart, a new worker) has its memory but an empty CPU and network until the next
reading; a container that is down has no row.

`resources-summary-<node>.csv` has one row per series: `samples`, `duration_s`,
`cpu_mean_percent`, `cpu_p95_percent` (nearest rank, as the load client), `cpu_max_percent`,
`mem_mean_mb`, `mem_max_mb`, and the totals `net_rx_mb`, `net_tx_mb`. To summarize only the
measurement window of a benchmark, without its warm-up:

```bash
java -jar devops/monitor/target/node-monitor.jar summarize \
  benchmarks/results/<run id>/resources-n1.csv --from <time_ms> --to <time_ms>
```

## How it measures

Everything is read from `/proc` of the node:

- **CPU** of a process: `utime + stime` of `/proc/<pid>/stat` between two readings (100 ticks per
  second). Of the node: the non-idle time of `/proc/stat` times the logical processors.
- **Memory**: `VmRSS` of `/proc/<pid>/status`; of the node, `MemTotal − MemAvailable`.
- **Container** of a process: the container id in `/proc/<pid>/cgroup`, named through the Docker
  Engine API (`GET /containers/json`). A process is named after its jar (`search-engine-service.jar`
  → `search`) or its program, so the three roles of a worker, all JVMs of one container, are
  measured apart.
- **Network**: `/proc/<pid>/net/dev` of any process of a container gives the counters of its network
  namespace, without `lo`. The node counts its interfaces without `lo`, `docker*`, `veth*` and
  `br-*`, so traffic between containers of the node is not counted twice.

Limits:

- Linux counts network per network namespace, not per process: the network of a worker is the sum
  of its roles. To measure one role alone, run it as its own worker (`WORKER_ROLES=search`).
- RSS counts shared pages in every process that maps them, so the sum of several Nginx workers is an
  upper bound.
- With Docker Desktop (Windows, macOS) the node is Docker's Linux VM: its CPU and memory are those
  of the VM, and traffic published to the host does not cross the VM's `eth0`. On the Linux lab
  computers the node is the computer itself. Official runs are made on the lab nodes.
- The monitor itself costs about 60 MB and under 1 % of one core with a 1 s interval; it appears in
  its own rows (`ts-monitor-<node>`).

Measured on one computer (Docker Desktop, Design A, 8 clients through the gateway, 7 400 requests/s):
`search` used about 3.3 cores, Nginx 0.8, Consul, the broker and the monitor under 1 % each. Killing
the search role left the worker without a row for one interval and its CPU and network empty for the
next one, after which the restarted JVMs were measured again.
