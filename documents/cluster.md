# Cluster contract – Stage 3

This document extends [`contracts.md`](contracts.md) from one machine to a cluster of lab
computers. It fixes the names, settings, endpoints and rules that every Stage 3 task builds on, so
that the crawler, indexer and search work can proceed in parallel. Like `contracts.md`, it changes
only through a dedicated pull request approved by the whole team.

Sections marked **Open — owner: Xn** are deliberately left for the task that designs them; that
task completes the section in its own pull request. Everything else is decided.

## 1. Vocabulary

| Term | Meaning |
|---|---|
| **Node** | One physical lab computer, identified by `NODE_NAME` (`n1`, `n2`, `n3`, …). Several containers on one computer are still one node. |
| **Worker** | One application deployment unit on a node, started from the single `worker` image and identified by `WORKER_ID`. It runs the roles listed in `WORKER_ROLES`. |
| **Role** | One of the three application tasks: `crawler`, `indexer`, `search`. Each role runs as its own JVM process (the existing service jar) inside the worker. |
| **Service instance** | One running role of one worker, registered in Consul. Two instances of a service on two nodes give two processes that can do the work. |
| **Data replica** | A copy of a document, of the index or of an index partition. A data replica is not a service instance. |
| **Supporting infrastructure** | Processes that are not application workers: Consul, the Nginx gateway and the ActiveMQ brokers. They are reported separately from the workers. |
| **Design A / Design B** | The two compared deployments (section 9), selected with `INDEX_BACKEND`. |

## 2. Topology

Minimum deployment, identical for both designs except for the index backend:

| Node | Supporting infrastructure | Worker (default roles) |
|---|---|---|
| `n1` | Consul server, Nginx gateway, ActiveMQ broker (primary) | `n1-w1`: crawler, indexer, search |
| `n2` | Consul server, ActiveMQ broker (failover) | `n2-w1`: crawler, indexer, search |
| `n3` | Consul server | `n3-w1`: crawler, indexer, search |

- Every service has at least two instances on distinct nodes in every measured configuration.
- Scaling configurations add nodes (`n4`, …) or change the roles of a worker. Adding processes on
  the same node is reported as **process scaling**, never as adding machines.
- Hosts, worker ids, process replicas and thread counts (`INDEXER_WORKERS`, Jetty threads) are
  reported separately for every run.

## 3. Workers and roles

- There is one container image, `thescratchers/worker:<version>`, containing the three service jars
  (`crawler-service.jar`, `indexer-service.jar`, `search-engine-service.jar`) and an entrypoint that
  starts one JVM per role in `WORKER_ROLES`.
- Any worker can take any role. Changing the roles of a worker means restarting it with another
  `WORKER_ROLES` value: no source change, no rebuild, no manual copy of files.
- A newly assigned worker obtains what it needs on its own: documents are read from the datalake
  replicas of other nodes (section 7.2) and the index state from the design's publication mechanism
  (section 9).
- `WORKER_ID` must be unique in the cluster and stable across restarts of the same worker; the
  convention is `<NODE_NAME>-w<n>`.

## 4. Configuration

Every value is read through `common.Config` (environment variable → JVM system property → default).
The settings of `contracts.md` section 1 still apply; these are added:

| Variable | Default | Used by | Meaning |
|---|---|---|---|
| `NODE_NAME` | host name | all | Physical node of the worker |
| `WORKER_ID` | `<NODE_NAME>-w1` | all | Worker identity, reported in logs, health and events |
| `WORKER_ROLES` | `crawler,indexer,search` | entrypoint | Roles started by the worker |
| `ADVERTISE_HOST` | first non-loopback IPv4 | all | Address registered in Consul and used by other nodes |
| `CONSUL_URL` | `http://localhost:8500` | all | Local Consul agent |
| `INDEX_BACKEND` | `sqlite` | indexer, search | `sqlite` = Design A, `hazelcast` = Design B |
| `BROKER_URL` | `failover:(tcp://n1:61616,tcp://n2:61616)?randomize=false&priorityBackup=true` in the cluster | all | Both brokers in priority order: every client uses `n1`, moves to `n2` only while `n1` is down and returns to `n1` when it is back (section 7.5) |
| `DATALAKE_REPLICAS` | `2` | crawler | Nodes that must hold a document before it is announced (section 7.2) |
| `HAZELCAST_MEMBERS` | — | indexer, search (B) | Comma-separated `host:5701` list of cluster members (TCP-IP join, no multicast) |
| `HAZELCAST_BACKUP_COUNT` | `1` | indexer, search (B) | Synchronous backups of every partition |
| `HAZELCAST_CLUSTER_NAME` | `thescratchers` | indexer, search (B) | Keeps lab clusters of different groups apart |

## 5. Ports

| Port | Process | Exposed outside the cluster |
|---|---|---|
| `80` | Nginx gateway | yes: the public search API only |
| `7001` / `7002` / `7003` | crawler / indexer / search role of a worker | no |
| `61616` | ActiveMQ broker | no |
| `8500` (HTTP), `8300`–`8302` | Consul | no (UI on 8500 for the demonstration only) |
| `5701` | Hazelcast member (Design B) | no |

With one worker per node the default ports never clash. Process scaling on one node uses the
`+10` rule of Stage 2 (7013, 7023, …).

## 6. Endpoints

### 6.1 Public search API (through the gateway)

| Public route | Internal route | Translation |
|---|---|---|
| `GET /api/search` | `GET /search` | strip the `/api` prefix |
| `GET /api/books/{book_id}` | `GET /books/{book_id}` | strip the `/api` prefix |
| `GET /api/search/filters` | `GET /search/filters` | strip the `/api` prefix |

Only these routes are public. The gateway forwards each request to one **ready** `search` instance
(section 8). `/health`, `/ready`, `/ingest/*`, `/index/*` and `/documents/*` are never exposed by the
gateway; they are reached directly on the instance address, inside the cluster.

### 6.2 Health and readiness

Every role exposes both endpoints; they answer different questions.

- `GET /health` — **liveness**: the process is up. Always `200` while the process runs:
  `{"service":"search-engine-service","status":"UP","worker_id":"n2-w1","node":"n2"}`.
  `worker_id` and `node` are new fields; existing consumers ignore them.
- `GET /ready` — **readiness**: the instance can do its work with the required state right now.
  `200` when ready, `503` when not, with
  `{"service":"...","ready":false,"worker_id":"n2-w1","node":"n2","reason":"index version 41 < 42"}`.

| Role | Ready when |
|---|---|
| crawler | datalake directory writable, ingestion log reachable, broker connection open |
| indexer | index store reachable (A: datamart open; B: member of the Hazelcast cluster), consumer connected to the broker |
| search (A) | local index present and its version ≥ the version it must serve (section 9, Open — owner: M1) |
| search (B) | **Open — owner: M4**, together with the choice of Hazelcast member or client for search. A partition migration alone must not make every search instance unready, because reads are still served from the backups |

### 6.3 Internal endpoints added in Stage 3

| Route | Role | Owner task | Purpose |
|---|---|---|---|
| `GET /documents/{book_id}/header`, `GET /documents/{book_id}/body` | crawler | P2 | Read a stored document from the node that holds a replica |
| further routes | — | the task that needs them | Added to `openapi.yaml` in the same pull request |

`GET /ready` and the new `/health` fields are added to `openapi.yaml` by the pull request that
implements them.

## 7. Coordination

### 7.1 Crawling — Open — owner: P1

Decided constraints: a book is downloaded by one crawler at a time; a crawler that dies before
finishing loses its claim and the book is retried by another one; a completed book is never
downloaded again (`already_available` stays idempotent). P1 documents here how work is queued,
claimed, acknowledged and retried.

### 7.2 Document placement — Open — owner: P2

Decided constraints: a document is announced with `BookDownloaded` only after `DATALAKE_REPLICAS`
nodes hold it complete; the event lists where it can be read; an indexer on any node reads it
through the `DocumentReader` port without manual copies. P2 documents placement, durability and the
shared view of the ingestion log.

### 7.3 Indexing — Open — owner: M1

Decided constraints (from `contracts.md`): competing consumers on `books.downloaded`; a message is
acknowledged only after the update is committed; re-indexing is idempotent; redelivery handles
retries and `ActiveMQ.DLQ` receives a message after 5 redeliveries. M1 documents which updates each
indexer owns and when an update counts as published in each design.
`books.indexed` is a non-durable topic, so a Design A copy that was down misses its events; M1
also documents how such a copy catches up (for example by index version) before it reports ready.

### 7.4 Events

The destinations and payloads of `contracts.md` section 4 are kept. Stage 3 only **adds** fields;
consumers must ignore fields they do not know, and the `version` field stays `1` while changes are
additive.

| Event | Added fields |
|---|---|
| `BookDownloaded` | `task_id`, `worker_id`, `locations` (where the document can be read, defined by P2) |
| `BookIndexed` | `task_id`, `worker_id`, `index_version` (defined by M1) |

### 7.5 Brokers — details owner: P3

Decided constraints:

- The two brokers are independent (no network of brokers, no shared store), so every producer
  and consumer must be on the same broker at all times:
  - `randomize=false` is mandatory: with the ActiveMQ default (`randomize=true`) each client would
    pick a broker at random, and a producer on `n1` would never reach a consumer on `n2`;
  - `priorityBackup=true` is mandatory: without it, the clients that moved to `n2` would stay
    there when `n1` returns while the clients that start or reconnect later would go to `n1`,
    splitting producers and consumers again.
- Messages persisted on a broker that fails wait on that broker until it returns; they are not
  lost, but they are not delivered meanwhile.
- Publishers that run inside an HTTP request (`BookDownloaded` from the crawler, `BookIndexed`
  from the indexer endpoints) must never block that request: when `BROKER_URL` uses `failover:`
  they add `timeout=3000` to it, so a send fails after 3 s instead of waiting for a broker.
  Consumers and subscribers keep waiting and reconnecting in the background. **Not implemented
  yet:** today both publishers (`ActiveMqBookDownloadedPublisher`, `BookIndexedPublisher`) use
  `BROKER_URL` as given, so with the cluster value and both brokers down a request would block.
  P3 implements this rule, with a test, in the pull request that introduces the failover URL.
- When that send fails, the work already done is kept and the HTTP answer is the one of
  `contracts.md` and `openapi.yaml`:
  - crawler (`POST /ingest/{book_id}`): the book stays stored and recorded as available, and the
    request answers `503 UNAVAILABLE`; repeating the request does not download the book again but
    publishes its `BookDownloaded` again. The caller is responsible for retrying until it gets
    `200`: the distributed crawl work queue (P1) treats a `503` as a failed attempt and retries
    it, and the `load-corpus` scripts retry with a delay (A2);
  - indexer endpoints: today the book stays indexed, the lost `BookIndexed` is logged and the
    request answers `2xx`, because the event only refreshes the search filter cache. This rule is
    **provisional**: in Design A, `BookIndexed` will carry `index_version` and publish the changes
    to the local copies, so losing it is not acceptable; M1 replaces this rule in its pull
    request.

P3 documents how the messages left on `n2` when the clients return to `n1` are drained, and
measures the failover and failback times.

## 8. Discovery and routing

- Each role registers itself in the **local Consul agent** when it starts and deregisters on a
  graceful shutdown:
  - service name: `crawler`, `indexer` or `search`;
  - service id: `<role>-<WORKER_ID>` (for example `search-n2-w1`);
  - address and port: `ADVERTISE_HOST` and the role port;
  - tags: `design-a` or `design-b`; meta: `worker_id`, `node`;
  - check: HTTP `GET /ready` every 2 s, timeout 1 s; an instance critical for 1 min is deregistered.
- **consul-template** renders the Nginx upstream from the **passing** `search` instances only and
  reloads Nginx when the set changes. A new instance enters the pool when its first readiness check
  passes; a failed one leaves it when its check fails.
- Target propagation time (check result → Nginx upstream): under 5 s. A6 measures the real value
  for an instance joining, one leaving and a recovered one returning.
- Every service keeps working without Consul (as in Stage 2). A background task checks every
  10 s that its instance is still registered in the local agent and registers it again when it is
  not, so an instance deregistered after a Consul restart or after more than 1 min of network
  isolation returns to the pool on its own once it is ready.

## 9. Index designs

| | Design A — complete local copies | Design B — distributed in-memory index |
|---|---|---|
| `INDEX_BACKEND` | `sqlite` | `hazelcast` |
| Index placement | One complete SQLite index per search instance | Partitions and `HAZELCAST_BACKUP_COUNT` backups in the RAM of the cluster members |
| Ports involved | `IndexStore`, `IndexReader` (SQLite adapters) | `IndexStore`, `IndexReader` (Hazelcast adapters) |
| Publication and visibility | **Open — owner: M1/M2** | **Open — owner: M1/M4** |

The use cases (`operations`) are the same in both designs; only the adapters wired in each `*App`
change with `INDEX_BACKEND`.

## 10. Tracing

Evidence for the node-by-task matrix comes from the logs and responses, never from memory.

- The gateway sets `X-Request-Id` (Nginx `$request_id`) when the client did not send one; every
  service reuses the incoming value or creates a UUID, returns it in the response together with
  `X-Worker-Id`, and logs it.
- A crawl or index task carries `task_id` from the request that created it through its events, so
  one book can be followed across workers.
- Every completed task writes one log line in this format:

  ```text
  task=<ingest|index|search> task_id=<id> book_id=<id or -> worker=<WORKER_ID> node=<NODE_NAME> outcome=<ok|failed|duplicate> ms=<elapsed>
  ```

## 11. Remaining dependencies

Replicating the application services does not remove these dependencies; their failure is part of
the fault tests and is reported, never hidden:

- **Nginx gateway**: a single instance on `n1` in the baseline; if it fails, the public API is
  unavailable even if every search instance is ready.
- **Consul servers**: three servers tolerate the loss of one; with two lost, the routing pool stops
  changing until quorum returns, but Nginx keeps its last upstream.
- **ActiveMQ**: two independent brokers with client failover in priority order; messages
  persisted on a broker that is down wait until it returns (section 7.5).

## 12. Experiments

- Run id: `<yyyyMMdd-HHmm>_<design-a|design-b>_<config>_r<n>`, for example
  `20261215-1730_design-b_3nodes_r2`.
- Results of a run live in `benchmarks/results/<run id>/` with `command.txt`, `host.txt` (one per
  node), the raw measurements and a summary. The report always cites the run id.
- Resource use per node comes from the node monitor, started on every node with the run id
  (`devops/monitor/monitor-up`): `resources-<node>.csv` and `resources-summary-<node>.csv`, which
  include the supporting processes (Consul, Nginx, brokers) and the monitor itself.
- Paired runs use the same corpus, tokenizer, query set, expected results, resource budgets and load
  settings. Query equivalence between the designs is checked on the same logical index state
  before any speed comparison.
