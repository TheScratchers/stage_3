## Deployment and discovery

### Topology

The cluster has three nodes, one lab computer each. Every node runs one **worker**, a Docker
container started from a single image that holds the three service jars and starts one JVM per role.
Supporting infrastructure is placed by node and reported apart from the workers:

| Node | Supporting infrastructure | Worker (default roles) |
|---|---|---|
| `n1` | Consul server, Nginx gateway, ActiveMQ broker (primary) | `n1-w1`: crawler, indexer, search |
| `n2` | Consul server, ActiveMQ broker (failover) | `n2-w1`: crawler, indexer, search |
| `n3` | Consul server | `n3-w1`: crawler, indexer, search |

Every service has at least two instances on different nodes in every measured configuration.
Machines and processes are counted separately: starting a second worker on the same node is
reported as *process scaling*, never as adding a machine.

### Starting a node

One command per node starts the worker and the infrastructure of that node, from the addresses
written once in `devops/deployment/cluster.env`:

```bash
./devops/deployment/node-up.sh a n1     # Design A; use b for Design B
```

Each container publishes its ports on the host, and the names `n1`, `n2`, `n3` resolve to those
addresses inside the containers. The broker URL of the contract
(`failover:(tcp://n1:61616,tcp://n2:61616)?randomize=false&priorityBackup=true`) therefore works
unchanged on every node. `randomize=false` and `priorityBackup=true` keep all producers and
consumers on the same broker, because the two brokers are independent and share nothing.

Before a run the clocks of the nodes are checked, since rebuilding an index compares timestamps
between nodes.

### Discovery and routing

- **Registration.** When a role starts, it registers in the Consul agent of its node as
  `<role>-<WORKER_ID>` with the tag of its design and an HTTP check on `GET /ready` every 2 seconds.
  A background task checks every 10 seconds that the registration is still there and registers
  again if Consul lost it, so an instance returns to the pool by itself after a Consul restart.
- **Readiness is not liveness.** `/health` says that the process is up; `/ready` says that it can
  do its work now. For a search instance of Design A, its local copy of the index is present (the
  condition on how far behind it may be comes with the replication of the index); for Design B the
  condition is still open in the cluster contract. For the crawler and indexer it means that their
  storage and broker connection work. Only ready instances receive traffic.
- **Gateway.** Nginx runs on `n1` with an upstream rendered by `consul-template` from the
  *passing* search instances of the design under test. When the set changes, the file is rendered
  again and Nginx reloads without dropping connections. The balancing method is `random two
  least_conn` (two random ready instances, the one with fewer active requests wins), because plain
  round-robin sent the first request of every Nginx worker process to the same instance at low load.
  A request that fails on one instance before answering is retried on another. If the instance
  refuses the connection (a crashed process) the retry is immediate; if it is frozen and answers
  nothing, the request waits for the gateway's read timeout (10 seconds) before the retry, so a hung
  instance can be seen by clients and is measured separately from a crash.
- **Public surface.** Only `GET /api/search`, `/api/search/filters` and `/api/books/{book_id}` are
  reachable through the gateway. Health, readiness, ingestion and indexing endpoints stay inside the
  cluster. With no ready instance the gateway answers `503` with the error envelope of the API.
- **Tracing.** The gateway gives every request an `X-Request-Id` if the client did not send one.
  The services return it with an `X-Worker-Id` header and write one log line per task with the task,
  its id, the worker and the node, which is what the node-by-task matrix of the results is built from. The clocks of the nodes are
  synchronised before every run, because the propagation times compare timestamps of different nodes.

### Measurements of this section

The times below are measured with `devops/evidence/` while one search instance is crashed and
restarted on a lab node (run ids in the table). The target of the contract is under 5 seconds.

| Event | Propagation time | Requests not answered with 2xx | Run id |
|---|---|---|---|
| An instance joins | TO FILL | TO FILL | TO FILL |
| An instance leaves (crash) | TO FILL | TO FILL | TO FILL |
| An instance leaves (frozen) | TO FILL | TO FILL | TO FILL |
| A crashed instance returns | TO FILL | TO FILL | TO FILL |

The same measurement is repeated with a frozen instance (`chaos.sh freeze`), because the gateway
needs longer to notice it than a crashed one.

### Known limits

- The gateway, and Consul once two of its three servers are lost, are single points of failure; the
  fault tests report what clients see in each case.
- The monitor reads each container's network, not each process's, and the resident memory of Nginx
  is over-counted because its worker processes share pages.
- (TO FILL after the lab runs: anything observed on the real cluster that differs from the single
  computer, with its run id.)
