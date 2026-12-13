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

**Physical hosts.** The reference runs used three class computers of the lab, one node each, with
the same hardware and software (`benchmarks/results/hosts/`):

| Node | Computer | Address | CPUs | Memory | Software |
|---|---|---|---|---|---|
| `n1` | PC-1512 | 10.22.146.112 | 8 | 16 GB | Windows, Docker 29.4.1 |
| `n2` | PC-1513 | 10.22.146.113 | 8 | 16 GB | Windows, Docker 29.4.1 |
| `n3` | PC-1514 | 10.22.146.114 | 8 | 16 GB | Windows, Docker 29.4.1 |

The services run inside the images, built with Maven 3.9.16 and JDK 21 (bytecode level 17), so the
Java installed on the lab computers (Java 26) is not used by the cluster.

### Diagrams of the two designs

Both designs share the nodes, the workers, the datalake, the brokers, Consul and the gateway. They
differ only in where the index lives and how a search reaches it (`INDEX_BACKEND`).

![Design A deployment](figures/design-a.svg)

*Figure 1. Design A: every search instance keeps a complete copy of the index and pulls the changes
of every indexer.*

![Design B deployment](figures/design-b.svg)

*Figure 2. Design B: the indexers form one Hazelcast cluster that holds the index in memory, and the
search instances are clients of it.*

The figures are drawn by `documents/report/figures/diagrams.py`.

### Data and index placement

| Data | Design A | Design B |
|---|---|---|
| Documents (datalake) | On 2 of the 3 nodes (`DATALAKE_REPLICAS=2`); the nodes of each book are chosen by highest random weight, so books spread evenly | Same |
| Ingestion log | One `ingestion.db` per crawler; the cluster view is the union of all of them | Same |
| Index written by the indexers | `datamart.db` of each indexer: only the books it indexed, as numbered changes | Hazelcast maps `books`, `postings`, `book_terms`, partitioned over the three indexers with 1 synchronous backup on another host |
| Index read by the searches | `search-copy.db` of each search instance: a complete copy, on disk | None: the search instances are clients and read from the members |
| Survives the loss of one node | Yes: every other node holds a complete copy | Yes: the backup of every lost partition is on another node |
| Survives the loss of two nodes | Yes, from the copy of the surviving node | No: partitions held only by the two lost nodes are lost until `POST /index/rebuild` (section 5.4, scenario 9) |

### Task ownership and the node-by-task matrix

No node owns a fixed set of books. Crawl requests and `BookDownloaded` messages are taken by any idle
crawler or indexer of any node (competing consumers), and searches are spread by the gateway.
Every task writes one log line with its id, worker and node, and `devops/evidence/TaskMatrix.java`
counts them. The matrices of the reference runs (`task-matrix.csv`) show every role working on every
node:

| Task | Outcome | Design A `n1` | `n2` | `n3` | Design B `n1` | `n2` | `n3` |
|---|---|---|---|---|---|---|---|
| ingest | ok | 7 | 7 | 6 | 7 | 7 | 6 |
| ingest | duplicate | 7 | 7 | 6 | 0 | 0 | 0 |
| index | ok | 14 | 12 | 14 | 8 | 6 | 6 |
| search | ok | 1,527 | 859 | 1,505 | 11 | 16 | 9 |
| search | failed | 1 | 0 | 0 | 0 | 0 | 0 |

Run ids: `20261211_design-a_3nodes_r1` and `20261211_design-b_3nodes_r1`. Reading the table:

- each of the 20 books was downloaded once, by one of the three crawlers;
- the 20 `duplicate` lines of design A come from a second load of the corpus at 15:20 UTC, before
  the node loss tests: the books were already held by the cluster, so they were announced again but
  not downloaded again;
- each announcement is indexed once, by whichever indexer takes it: 20 index tasks at 13:44 UTC and
  20 more after the second announcement at 15:20 UTC in design A (indexing is idempotent), and 20 in
  design B, which had a single load;
- the search counts of design A cover the whole session, including the probes of the fault tests,
  while those of design B were collected right after the load; they show the spread over the nodes,
  not a load comparison.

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
  do its work now. For a search instance of Design A, its local copy has caught up with its peers
  and no change seen on a reachable peer has waited more than `INDEX_MAX_LAG_SECONDS`; for Design B,
  its Hazelcast client is connected to the cluster. For the crawler and indexer it means that their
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
