# Fault injection tools

Tools for the fault tests of `documents/cluster.md` (section 11). They act on the containers
started by `devops/deployment/node-up.sh`, and write their measurements next to the other results
of a run (`benchmarks/results/<run id>/`, section 12).

| Script | What it does | Writes |
|---|---|---|
| `chaos.sh <action> <design> <node> <component> [worker] [run id]` | Injects one fault into one component of a node | `chaos-events.csv` (one line per fault, with its time in ms) |
| `probe.sh <name> <url> [run id]` | Requests a URL every 0.2 s while the faults happen | `probe-<name>.csv` (one line per request) and `probe-<name>-summary.txt` (failures and longest outage) |
| `drain.sh <design> <from node> <to node> [run id]` | After a broker failback, moves the messages left on `<from node>` to `<to node>` (`documents/cluster.md` section 7.5) | `drain-<from node>.txt` (messages moved per queue) |

Actions of `chaos.sh`:

| Action | Docker | Simulates |
|---|---|---|
| `crash` | `docker kill` | Abrupt failure: the process dies without a clean shutdown and stays down |
| `stop` | `docker stop` | Clean shutdown: the service deregisters from Consul and stays down |
| `freeze` | `docker pause` | A hung node: connections are not refused, they just get no answer |
| `recover` | `docker start` / `docker unpause` | Back to running, whatever the fault was |

Components: `worker`, `broker`, `consul`, `gateway`, or `node`: every container of that node and
design at once (its workers, broker and Consul agent, and the gateway on `n1`), with one Docker
command so they all fail at the same moment. Run `chaos.sh` on the computer of the node it targets.
`probe.sh` can run anywhere that reaches the URL.

A `node` line of `chaos-events.csv` has `all` in the `worker` column and `ts-<design>-<node>-w*` as
the container; what each container was doing before the fault is printed on the console.

## Example: broker failover and failback

```bash
RUN=20261215-1730_design-a_3nodes_chaos-broker_r1
./devops/chaos/probe.sh search "http://n1/api/search?q=whale" $RUN &        # client view
./devops/chaos/chaos.sh crash   a n1 broker 1 $RUN    # clients move to n2 (failover)
sleep 30
./devops/chaos/chaos.sh recover a n1 broker 1 $RUN    # clients return to n1 (failback)
sleep 30
./devops/chaos/drain.sh a n2 n1 $RUN                   # on n2: move what is left on n2 to n1
kill %1                                                # writes the probe summary
```

The failover time is measured from the `crash` line of `chaos-events.csv` to the
`BrokerConnectionMonitor` log line saying that the clients reconnected. The failback time is
measured from `recover` to their return to `n1`.

`drain.sh` runs on `n2` once the clients are back on `n1`. The two brokers are independent, so the
requests and events queued on `n2` that nobody took before the failback have no consumer there
any more; it moves them to `n1` (`drain-n2.txt` records how many). It never loses a message: at
worst one is sent twice, which is harmless.

## Example: one node, then two nodes, are lost

Scenario 1 of the fault tests (one node) and scenario 2 (two nodes at once, a limit test with three
nodes, because only one copy of each document survives). Each `chaos.sh` runs on the computer of the
node it fails; the probes run on a surviving one.

```bash
RUN=20261216-1000_design-a_3nodes_chaos-node_r1
./devops/chaos/probe.sh search "http://n1/api/search?q=whale" $RUN &    # on n1
./devops/chaos/chaos.sh crash   a n2 node 1 $RUN                         # on n2
sleep 60
./devops/chaos/chaos.sh recover a n2 node 1 $RUN                         # on n2
sleep 60
kill %1
```

For two nodes, run `crash ... n2 node` on n2 and `crash ... n3 node` on n3 within the same second,
keep both down for the whole measurement window, and recover both. A disconnected network cable
is also a node loss; `chaos.sh` cannot record it, so write its time down by hand in the run notes.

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
