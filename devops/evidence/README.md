# Evidence tools (A6)

Tools that turn the logs and the gateway's answers of a cluster run into the evidence required by
`documents/cluster.md` sections 6.1 and 10: which node did which task, and how long the gateway
takes to start and stop routing to an instance. They need only a JDK 21 (`java <file>.java`) and
Docker; every command runs from the repository root and writes into `benchmarks/results/<run id>/`.

| Tool | Runs on | Writes |
|---|---|---|
| `collect-logs.sh <run id> <node>` / `collect-logs.ps1` | each node, after the run | `logs-<node>.log`: the logs of the containers of that worker (worker, Consul, brokers and gateway of the node; not the node monitor) |
| `TaskMatrix.java <run dir>` | one computer, with the `logs-*.log` of every node in the run directory | `task-matrix.csv` (task, node, worker, outcome, count) and `book-trail.csv` (who ingested and who indexed each book) |
| `RouteProbe.java <name> <url> [run id]` | any computer that reaches the gateway | `route-<name>.csv`: `epoch_ms,status,upstream` (the `X-Upstream-Addr` of each answer), every 50 ms; the timeout is 12 s, above the 10 s `proxy_read_timeout`, so a frozen instance is recorded |
| `Propagation.java <run dir> <name> [n1=<ip> ...]` | the same computer, after the run | `propagation.csv`: leave and join time of every worker fault of `chaos-events.csv` |

## Node-by-task matrix

```bash
RUN=20261215-1730_design-a_3nodes_r1
# on every node (after the load and the searches of the run):
./devops/evidence/collect-logs.sh $RUN n1          # PowerShell: .\devops\evidence\collect-logs.ps1 $RUN n1
# copy logs-n2.log and logs-n3.log into benchmarks/results/$RUN/ on one computer, then:
java devops/evidence/TaskMatrix.java benchmarks/results/$RUN
```

The table counts `ok`, `failed` and `duplicate` tasks per node and worker for `ingest`, `index` and
`search`. `book-trail.csv` joins the `ingest` and `index` lines of a book by `task_id`, so it shows
a book downloaded by one node and indexed by another. Only the queue tasks carry the `task_id` of
the crawl; an HTTP task has its own request id and appears with an empty `ingested_by` or
`indexed_by`.

## Join and leave times

Start the probe before the first fault and stop it (Ctrl+C) after the last recovery, while
`chaos.sh` (`devops/chaos`) injects the faults with the same run id:

```bash
RUN=20261215-1800_design-a_3nodes_gateway_r1
java devops/evidence/RouteProbe.java search "http://<n1 address>/api/search?q=whale" $RUN &
./devops/chaos/chaos.sh crash   a n2 worker 1 $RUN     # on n2: the instance leaves
sleep 20
./devops/chaos/chaos.sh recover a n2 worker 1 $RUN     # on n2: it comes back
sleep 20
kill %1
java devops/evidence/Propagation.java benchmarks/results/$RUN search
```

`chaos.sh` writes `chaos-events.csv` on the computer that injects each fault, so every node has its
own. Copy them into the run directory of the probe's computer with the node in the name
(`chaos-events-n2.csv`, `chaos-events-n3.csv`): `Propagation` reads every `chaos-events*.csv`,
merges them and orders them by time. Node addresses come from `cluster.env` (on one computer, which
has `host-gateway`, pass them: `n1=127.0.0.1`).

**Clocks.** The time of a fault comes from the clock of the node that injected it and the time of
each answer from the clock of the probe's computer, so the clocks must be synchronised before the
run (the check in `devops/deployment/README.md`, step 3). An offset between them goes straight
into the times.

- **leave**: from the fault to the last request in which Nginx still tried that instance, including
  attempts that failed and were retried on another one. The target is under 5 s.
- **join**: from `recover` to the first request answered by that instance. It includes the start of
  the JVM, the first passing `/ready` check and the reload of Nginx.
- `non_2xx_requests`: requests of the probe that did not answer 2xx until the next event of the same
  node. Zero means that no client saw the fault.
