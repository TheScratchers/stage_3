# Fault injection tools

Tools for the fault tests of `documents/cluster.md` (section 11). They act on the containers
started by `devops/deployment/node-up.sh`, and write their measurements next to the other results
of a run (`benchmarks/results/<run id>/`, section 12).

| Script | What it does | Writes |
|---|---|---|
| `chaos.sh <action> <design> <node> <component> [worker] [run id]` | Injects one fault into one component of a node | `chaos-events.csv` (one line per fault, with its time in ms) |
| `probe.sh <name> <url> [run id]` | Requests a URL every 0.2 s while the faults happen | `probe-<name>.csv` (one line per request) and `probe-<name>-summary.txt` (failures and longest outage) |

Actions of `chaos.sh`:

| Action | Docker | Simulates |
|---|---|---|
| `crash` | `docker kill` | Abrupt failure: the process dies without a clean shutdown and stays down |
| `stop` | `docker stop` | Clean shutdown: the service deregisters from Consul and stays down |
| `freeze` | `docker pause` | A hung node: connections are not refused, they just get no answer |
| `recover` | `docker start` / `docker unpause` | Back to running, whatever the fault was |

Components: `worker`, `broker`, `consul`, `gateway`. Run `chaos.sh` on the computer of the node it
targets. `probe.sh` can run anywhere that reaches the URL.

## Example: broker failover and failback

```bash
RUN=20261215-1730_design-a_3nodes_chaos-broker_r1
./devops/chaos/probe.sh search "http://n1/api/search?q=whale" $RUN &        # client view
./devops/chaos/chaos.sh crash   a n1 broker 1 $RUN    # clients move to n2 (failover)
sleep 30
./devops/chaos/chaos.sh recover a n1 broker 1 $RUN    # clients return to n1 (failback)
sleep 30
kill %1                                                # writes the probe summary
```

The failover time is measured from the `crash` line of `chaos-events.csv` to the
`BrokerConnectionMonitor` log line saying that the clients reconnected. The failback time is
measured from `recover` to their return to `n1`.

## Example: a search worker crashes

```bash
RUN=20261215-1800_design-a_3nodes_chaos-search_r1
./devops/chaos/probe.sh search "http://n1/api/search?q=whale" $RUN &
./devops/chaos/chaos.sh crash   a n2 worker 1 $RUN    # Consul marks it critical; Nginx stops routing to it
sleep 20
./devops/chaos/chaos.sh recover a n2 worker 1 $RUN
sleep 20
kill %1
```

`probe-search-summary.txt` gives the longest outage that a client saw. Zero means the gateway
never sent a request to the dead instance.
