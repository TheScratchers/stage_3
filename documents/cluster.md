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
| `CRAWLER_WORKERS` | `1` | crawler | Threads taking books from the crawl work queue (section 7.1) |
| `TASK_LOG_SEARCH` | `true` | search | `false` turns off the `task=search` log line (section 10) |
| `DATALAKE_REPLICAS` | `2` in the cluster (`1` without it) | crawler | Nodes that must hold a document before it is announced (section 7.2) |
| `INDEX_PEERS` | — | search (A) | Comma-separated `host:port` list of every indexer and search instance, the same on all nodes (an instance skips itself). Search copies pull index changes from them (section 9.1). Empty = one machine, as in Stage 2: search reads the indexer's `datamart.db` |
| `INDEX_MAX_LAG_SECONDS` | `10` | search (A) | How long a ready copy may take to apply a change it knows about before it stops being ready (section 9.1) |
| `HAZELCAST_MEMBERS` | — | indexer, search (B) | Comma-separated `host:port` list of the cluster members, that is, of every indexer (TCP-IP join, no multicast). Indexers join them; search clients connect to them (section 9.2) |
| `HAZELCAST_PORT` | `5701` | indexer (B) | Port of the Hazelcast member embedded in the indexer, advertised on `ADVERTISE_HOST`. The `n`-th worker of a node uses `5700 + n` |
| `HAZELCAST_BACKUP_COUNT` | `1` | indexer (B) | Synchronous backups of every partition |
| `HAZELCAST_CLUSTER_NAME` | `thescratchers` | indexer, search (B) | Keeps lab clusters of different groups apart |

## 5. Ports

| Port | Process | Exposed outside the cluster |
|---|---|---|
| `80` | Nginx gateway | yes: the public search API only |
| `7001` / `7002` / `7003` | crawler / indexer / search role of a worker | no |
| `61616` | ActiveMQ broker | no |
| `8500` (HTTP), `8300`–`8302` | Consul | no (UI on 8500 for the demonstration only) |
| `5701` | Hazelcast member embedded in the indexer (Design B) | no |

With one worker per node the default ports never clash. Process scaling on one node uses the
`+10` rule of Stage 2 (7013, 7023, …) and `+1` for the Hazelcast member (5702, 5703, …).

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
| crawler | datalake directory writable, ingestion log reachable, broker connection open, every crawl queue worker taking requests (section 7.1) |
| indexer | index store reachable (A: datamart open; B: member of the Hazelcast cluster), consumer connected to the broker |
| search (A) | the local copy has caught up since it started and its lag is under `INDEX_MAX_LAG_SECONDS` (section 9.1) |
| search (B) | its Hazelcast client is connected to the cluster (section 9.2). A partition migration does not disconnect the client, so it does not make search instances unready. After every member has stopped the index is empty, and a search is ready with no books until `POST /index/rebuild` restores it |

### 6.3 Internal endpoints added in Stage 3

| Route | Role | Owner task | Purpose |
|---|---|---|---|
| `GET /documents/{book_id}/header`, `GET /documents/{book_id}/body` | crawler | P2 | Read a stored document from the node that holds a replica |
| `GET /documents`, `GET /documents/{book_id}`, `PUT /documents/{book_id}` | crawler | P2 | List the books a node holds, find one, store a replica (section 7.2) |
| `GET /index/versions` | indexer, search (A) | M2 | Version held for each index origin (section 9.1) |
| `GET /index/changes?origin=&after=&limit=` | indexer, search (A) | M2 | Changes of one origin after a version, in order (section 9.1) |
| `POST /crawl/{book_id}` | crawler | P1 | Add a book to the crawl work queue (section 7.1) |
| further routes | — | the task that needs them | Added to `openapi.yaml` in the same pull request |

`GET /ready` and the new `/health` fields are added to `openapi.yaml` by the pull request that
implements them.

## 7. Coordination

### 7.1 Crawling — owner: P1

- **Queue.** Books to crawl wait in the persistent ActiveMQ queue `crawl.requests`
  (`contracts.md` section 4). `POST /crawl/{book_id}` on any crawler adds one and answers `202` with
  its `task_id` at once; the download happens later on whichever crawler takes it. Queueing follows
  the publisher rule of section 7.5: with no broker reachable it answers `503` within about 3 s.
  `POST /ingest/{book_id}` still ingests on the crawler that receives it.
- **Claim.** Every crawler runs `CRAWLER_WORKERS` consumer threads (competing consumers, prefetch 1),
  so the broker hands each request to one crawler, and an idle crawler of any node takes the next
  one. Requests carry `JMSXGroupID=book-<book_id>`: two requests for the same book go to the same
  crawler, one after the other, so a book is never downloaded by two crawlers at once.
- **Acknowledgement.** A consumer uses a transacted session and commits it only after the book is
  stored, recorded as available and announced with `BookDownloaded`. A book that Gutenberg answers
  `404` for is also acknowledged (recorded as failed): retrying cannot succeed.
- **Retry.** Any other failure (Gutenberg error or timeout, storage error, broker unavailable when
  announcing, i.e. the `503` of section 7.5) rolls the session back. A crawler that dies holds an
  open transaction that the broker drops with its connection. The broker redelivers the request up
  to 5 times and then moves it to `ActiveMQ.DLQ`, where it stays as evidence of the failed task.
  Because of the message group (`JMSXGroupID=book-<id>`), a failed book is retried on the **same
  crawler while it is alive**; only if that crawler dies does the group move to another one.
- **Workers do not die.** A broker error in a worker (a commit or rollback that fails, a broken
  session) does not end it: it opens a new session and goes on, and the uncommitted request goes
  back to the queue. While a worker has no session, the crawler is not ready (section 6.2).
- **No duplicate downloads.** Ingesting is idempotent: a book already recorded as available on any
  node (the shared ingestion log, section 7.2) is not downloaded again, only announced again.

### 7.2 Document placement — owner: P2

Decided constraints: a document is announced with `BookDownloaded` only after `DATALAKE_REPLICAS`
nodes hold it complete; the event lists where it can be read; an indexer on any node reads it
through the `DocumentReader` port without manual copies.

- **Placement.** The crawler that downloads a book stores it in its own datalake and then sends it
  with `PUT /documents/{book_id}` to crawlers of other nodes until `DATALAKE_REPLICAS` nodes hold it:
  - one replica per node: another worker on the same node does not count, since it shares the
    computer;
  - candidates are the crawlers of the design that are ready in Consul;
  - nodes are tried in an order that depends on the book (highest random weight), so books spread
    evenly and a book always prefers the same nodes; a node that fails is skipped for the next one.
- **Announcement.** Only then is the book recorded as available and `BookDownloaded` published, with
  `locations`: the `host:port` of every crawler that holds it, the one that downloaded it first. If
  fewer nodes could store it, nothing is recorded or published: `POST /ingest/{book_id}` answers
  `503` and the crawl queue retries (section 7.1). A replica records the book as available on its
  own node, with the downloading crawler and itself as locations.
- **Reading.** An indexer reads a book from its local files when the paths of the event exist on its
  node, and otherwise from the first location that answers `GET /documents/{book_id}/header` and
  `/body`. A failure on every location is an indexing failure, so the message is redelivered.
- **Shared ingestion log.** Each crawler keeps its own `ingestion.db`, with the books its node holds
  and their locations; the shared view is the union of all of them:
  - a crawler that does not hold a book asks the other crawlers (`GET /documents/{book_id}`) before
    downloading it, so a book stored on any node is only announced again;
  - `GET /ingest/status/{book_id}` and `GET /ingest/list` answer for the whole cluster;
  - the indexer's book source (`POST /index/update/{book_id}`, `POST /index/rebuild`) merges its
    node's log with every crawler's `GET /documents`.

  A crawler that does not answer is skipped: its books are still reported by the other nodes that
  hold them.
- **Durability.** Documents are written to a temporary file and renamed, so a replica is either
  absent or complete. With `DATALAKE_REPLICAS = 2` every document survives the loss of one node.
  Limits:
  - a replica lost with a node's disk is not created again; the book stays readable from the other
    node;
  - a book whose nodes are all lost is no longer reported by any crawler, so ingesting it again
    downloads it again;
  - with `DATALAKE_REPLICAS > 2`, an attempt that fails after storing some replicas leaves the book
    available on fewer nodes than required;
  - peers are found in Consul, so without Consul (one machine, `start-all`) `DATALAKE_REPLICAS`
    must be `1`. That is the default of the services and of `node-up` on a single computer; the
    cluster Compose files set `2`.
- **Implementation.**
  - crawler: `HttpDocumentReplicas`, `ClusterIngestionLog` and `DocumentController`;
  - indexer: `ReplicatedDocumentReader` and `ClusterBookSource`;
  - common: `ConsulCatalog` and `DocumentsClient`.

  Tests: `HttpDocumentReplicasTest`, `ClusterIngestionLogTest`, `ClusterIngestionTest`,
  `DocumentControllerTest`, `ReplicatedDocumentReaderTest` and `ClusterBookSourceTest`.

### 7.3 Indexing

- **Ownership.** Indexers are competing consumers on `books.downloaded`: the indexer that receives
  a message owns that update until it acknowledges it. No indexer owns a fixed set of books.
- **Completion.** A message is acknowledged only after the update is committed:
  - Design A: the SQLite transaction in the indexer's own `datamart.db`;
  - Design B: the `books` entry of the new generation, including its synchronous backups
    (section 9.2).
- **Retries.** An indexer that fails or dies before acknowledging leaves the message to the broker,
  which redelivers it to any indexer; after 5 redeliveries it goes to `ActiveMQ.DLQ`. Repeating an
  update is harmless because indexing a book is idempotent.
- **Publication.** A committed update is not necessarily visible yet: section 9 defines when a search
  sees it. In both designs `BookIndexed` is only a notification, and no update depends on it.
- **Rebuild.** `POST /index/rebuild` removes the books missing from the shared ingestion log
  (section 7.2). A book whose nodes are all unreachable during the rebuild counts as missing, so it
  is run with every node up.
  - Design A: it and `GET /index/status` cover only the books held by the indexer that receives the
    request. To remove every unavailable book, the rebuild is sent to each indexer, one at a time.
  - Design B: one request to any indexer covers the whole index.

### 7.4 Events

The destinations and payloads of `contracts.md` section 4 are kept. Stage 3 only **adds** fields;
consumers must ignore fields they do not know, and the `version` field stays `1` while changes are
additive.

| Event | Added fields |
|---|---|
| `BookDownloaded` | `task_id`, `worker_id`, `locations` (`host:port` of the crawlers that hold the document, section 7.2) |
| `BookIndexed` | `task_id`, `worker_id`; in Design A also `index_origin` (string) and `index_version` (integer), which identify the change (section 9.1) |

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
  from the indexer endpoints) must never block that request. When `BROKER_URL` uses `failover:`
  they add three options to it (`common.infrastructure.BrokerUrls.forPublisher`):
  - `timeout=3000`: a message send waits at most 3 s for a broker;
  - `startupMaxReconnectAttempts=1`: opening a connection tries each broker of the list once and
    then fails. `timeout` alone does not cover it: without this option, opening a connection with
    both brokers down waits forever;
  - `nested.connectionTimeout=3000`: a TCP connection to a node that does not answer (powered off
    rather than refusing) gives up after 3 s instead of 30 s.

  So with no broker reachable a publish fails in at most 3 s per broker of the list; with `n1`
  down it still reaches `n2`. Consumers and subscribers keep the URL as given and keep waiting and
  reconnecting in the background. Tests: `BrokerUrlsTest`, `BookIndexedPublisherTest`,
  `ActiveMqBookDownloadedPublisherTest`.
- When that send fails, the work already done is kept and the HTTP answer is the one of
  `contracts.md` and `openapi.yaml`:
  - crawler (`POST /ingest/{book_id}`): the book stays stored and recorded as available, and the
    request answers `503 UNAVAILABLE`; repeating the request does not download the book again but
    publishes its `BookDownloaded` again. The caller is responsible for retrying until it gets
    `200`: the distributed crawl work queue (P1) treats a `503` as a failed attempt and retries
    it, and the `load-corpus` scripts retry with a delay (A2);
  - indexer endpoints: the book stays indexed, the lost `BookIndexed` is logged and the request
    answers `2xx`. No update is lost: Design A copies also poll for changes, and in Design B the
    update is already visible. Only the cached search filters depend on the event, until the next
    one arrives.

- **Draining `n2` after a failback.** When `n1` returns, the clients go back to it and the messages
  still queued on `n2` have no consumer. Once the clients are on `n1`, `devops/chaos/drain.sh a n2 n1`
  runs `BrokerDrain` (broker module) in the broker container of `n2`. It moves every message of
  `crawl.requests` and `books.downloaded` to `n1`, keeping the text, `JMSXGroupID` and the other
  properties:
  - each message is committed on `n1` before it is removed from `n2`, so none is lost;
  - if the tool stops between both commits, that message is sent twice, which is harmless
    because ingesting and indexing are idempotent;
  - `books.indexed` is a topic and keeps nothing.

  Test: `BrokerDrainTest`. The failover and failback times are measured in the fault tests (P6).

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
| Index placement | One complete SQLite index per search instance | Partitions and `HAZELCAST_BACKUP_COUNT` backups in the RAM of the cluster members (the indexers) |
| Ports involved | `IndexStore`, `IndexReader` (SQLite adapters) | `IndexStore`, `IndexReader` (Hazelcast adapters) |
| Publication | Every copy pulls the changes it is missing | None: indexers write to the shared index |
| Visible to a search | When the copy that answers has applied the change | When the indexer commits the book |
| Durability of the index | On the disk of every copy | In RAM only: rebuilt from the documents after a full stop |
| Implemented by | M2 (publication), A4 (reader, readiness) | M4 (store), A4 (reader) |

The use cases (`operations`) are the same in both designs; only the adapters wired in each `*App`
change with `INDEX_BACKEND`.

### 9.1 Design A — publication to the local copies

**Files.** Each indexer writes only its own `datamart.db`, which holds just the books it indexed.
Each search instance writes only its own complete copy, `DATA_DIR/datamarts/search-copy.db`. Every
file still has a single writer, and a worker needs no file from another role.

**Versions.** There is no global version counter; every indexer numbers its own changes.

- An **origin** is one indexer database, identified by `index_origin` = `<WORKER_ID>:<uuid>`. The
  UUID is created with the database and stored in it, so an indexer that loses its disk becomes a new
  origin instead of reusing numbers.
- `index_version` is 1, 2, 3, … within an origin. It is assigned inside the transaction that commits
  the change, so version order is commit order. Removing a book is also a change and leaves a
  tombstone.
- The version of a copy is the last version applied **for each origin**, for example
  `{"n1-w1:3f2a…": 41, "n2-w1:9c07…": 38}`. It is stored in the same transaction as the changes.

**Pull.** A copy asks its `INDEX_PEERS` for the changes it is missing when a `BookIndexed` arrives and
also every second. A copy that was down, or that missed an event, catches up in the same way.

1. `GET /index/versions` returns the versions the peer holds:
   `{"versions":{"n1-w1:3f2a…":42}}`.
2. `GET /index/changes?origin=n1-w1:3f2a…&after=41&limit=10` returns changes in version order, each
   with everything needed to apply it:

   ```json
   {"origin":"n1-w1:3f2a…","up_to":42,"changes":[
     {"index_version":42,"type":"upsert","indexed_at":"2026-12-15T17:30:00Z",
      "book":{"book_id":1342,"title":"…","author":"…","language":"en","year":1998},
      "postings":{"pride":50,"prejudice":8}}]}
   ```

   A removal has `"type":"delete"`, its time in `indexed_at`, and a `book` with only `book_id`.
3. The copy applies the page in one transaction and moves its version for that origin to `up_to`. It
   repeats until it holds the version reported by the peer. Versions can be skipped, because only the
   latest change of each book is kept.

Search copies serve both routes too, for every origin they hold, so a new copy can be completed
while an origin is down. They keep no history per origin: for each book, a copy stores only the
winning change (or its tombstone) with its origin, version and `indexed_at`. A change that lost a
conflict is therefore not returned, but `up_to` still covers it; the puller gets the winning change
when it pulls the other origin.

**Conflicts.** When two origins have changed the same book, the change with the later `indexed_at`
wins (ties: the greater `index_origin`), so all copies converge whatever order they pull in. A losing
change is skipped but still advances the version. Two upserts of the same document have the
same content, so the clocks only matter between an upsert and a removal. Removals come from
`POST /index/rebuild`, so node clocks must be synchronised (NTP) before it is used in the cluster.

**Readiness.** Requiring the newest version at all times would remove every copy from the pool
whenever a book is indexed. Instead:

1. *Starting:* the copy asks every peer for its versions (timeout 3 s) and becomes ready once it
   reaches the highest one reported for each origin. If no peer answers, a copy that already has data
   becomes ready after `INDEX_MAX_LAG_SECONDS`, and an empty one stays unready.
2. *Running:* it stays ready unless a version it has seen on a reachable peer has been waiting for
   longer than `INDEX_MAX_LAG_SECONDS`.

Versions that only an unreachable peer holds are not required, so losing a node does not make the
survivors unready.

`GET /ready` of a Design A search instance is that rule on top of its local index being readable
(A4, `SearchApp.copyReadiness` over the state of the pull that M2 keeps: whether the starting
catch-up has finished and, for each origin, the version applied and the current lag). When it is
not ready the answer carries the reason, for example
`index version 41 < 42 of origin n1-w1:3f2a, still catching up` while starting, or
`..., waiting for more than 10 s` once running, and Consul takes the instance out of the gateway's
pool until it recovers. Deployment: `node-up` sets `INDEX_PEERS` (every indexer and search instance
of `cluster.env`) and `INDEX_MAX_LAG_SECONDS` for Design A.

**Guarantees and limits.**

- Copies may differ for a short time: two consecutive queries routed to different copies can see
  different states. The target is about 1 s; M5 measures it as freshness, from `indexed_at` until
  every ready copy has applied the change.
- A change that no copy has pulled yet exists only on its origin. If that node stops, the change is
  delayed until it returns; if its disk is lost, the book must be indexed again from the datalake.
- If a peer stops after serving a page that skips a losing change and before serving the winning one,
  that book is delayed until another peer serves the winning change. If no peer still holds it, the
  book must be indexed again.
- Each copy costs a complete index on disk, plus the indexer's own database. M5 reports both.

### 9.2 Design B — distributed index

**Placement.** Three Hazelcast `IMap`s, each with `HAZELCAST_BACKUP_COUNT` synchronous backups:

| Map | Key | Value |
|---|---|---|
| `books` | `book_id` | metadata, `indexed_at` and current **generation** |
| `postings` | term | for each `book_id`, its frequency in each stored generation |
| `book_terms` | `book_id` | every term that may hold postings of the book, needed to remove them |

**Members and clients.** Each indexer embeds a Hazelcast member, so the index is held in the
indexers' memory. Search instances are Hazelcast clients: they hold no data and send each read straight
to the member that owns the partition. Starting, stopping or adding a search instance therefore never
moves partitions, and only the loss of an indexer (or of its node) does.

A query reads one `postings` entry per term from the members that own them. A backup only protects
against the loss of a computer if it is on another one, so members use host-aware partition groups,
and each member on a node has its own port (`HAZELCAST_PORT`).

**Visibility.** Writes to several keys are not atomic, so each time a book is indexed it gets a new,
unique generation:

1. add the new terms to `book_terms`, keeping those already there, and then write the postings of the
   new generation next to the current ones;
2. put the `books` entry with the new generation: **this is the commit**, and the update is visible
   from here on;
3. remove the postings of every other generation, and then leave only the new terms in `book_terms`.

A reader reads the postings first and `books` next, and ignores postings that are not of the current generation; if it finds only an older generation
for a book, it reads the postings again. It therefore sees each book in its previous or in its new
version. If an indexer dies before step 2, nothing becomes visible and the message is redelivered; the
next indexing of the book removes what was left.

**Concurrent writes.**

- *Different books, same term:* indexers share the `postings` entries, so a plain get and put would
  lose updates. Every change to `postings`, including removals, uses an `EntryProcessor`, which is
  atomic per key.
- *Same book:* a `BookDownloaded` can be published twice (section 7.5) and reach two indexers. An
  indexer holds the Hazelcast lock of the `book_id` in `books` during the three steps, and also while
  it removes a book. Reads do not wait for the lock, and Hazelcast releases it if its holder dies.

**Guarantees and limits.**

- With one backup the index survives the loss of one node. Losing two at once, or a second one before
  the backups are restored, can lose partitions; stopping every member loses the whole index.
- Lost data is restored with `POST /index/rebuild`, which needs the documents to be readable from
  that indexer (P2, M3).
- Stop words are indexed, so the `postings` entries of common terms (`the`, `and`) grow with the
  number of books and every update of those terms goes to the member that owns them. M6 measures this.
- The indexers serve the reads of the searches from the partitions they own, so search latency may
  rise while they index. M5 measures it; if it matters, Hazelcast can move to its own process per node.

## 10. Tracing

Evidence for the node-by-task matrix comes from the logs and responses, never from memory.

- The gateway sets `X-Request-Id` (Nginx `$request_id`) when the client did not send one; every
  service reuses the incoming value or creates a UUID, returns it in the response together with
  `X-Worker-Id`, and logs it.
- A crawl or index task carries `task_id` from the request that created it through its events, so
  one book can be followed across workers:
  - `POST /ingest/{book_id}`: the request id; `POST /crawl/{book_id}`: the `task_id` it returns;
  - `BookDownloaded` carries that `task_id` and the `worker_id` that stored the book;
  - `BookIndexed` from the queue consumer carries the same `task_id` and the `worker_id` that indexed
    the book. `BookIndexed` from `POST /index/update/{book_id}` and the rebuild carries only
    `worker_id`.
- Every completed task writes one log line (logger `task`) in this format:

  ```text
  task=<ingest|index|search> task_id=<id> book_id=<id or -> worker=<WORKER_ID> node=<NODE_NAME> outcome=<ok|failed|duplicate> ms=<elapsed>
  ```

  | Task | Written by | `task_id` | `duplicate` when |
  |---|---|---|---|
  | `ingest` | `POST /ingest/{book_id}`; the crawl queue consumer, once per attempt | request id; crawl `task_id` | the book was already available |
  | `index` | `POST /index/update/{book_id}`; the `books.downloaded` consumer, once per attempt | request id; `task_id` of the event (`-` if absent) | — |
  | `search` | `GET /search` | request id | — |

  An HTTP task is `ok` below status 400 and `failed` otherwise. A failed queue attempt that is
  retried writes `failed`, and its retry writes its own line.
- `TASK_LOG_SEARCH=false` turns off only the `task=search` lines (the headers stay). One line per
  search costs about 7 % throughput under load (8 clients, Docker), so M5 benchmarks state whether
  it was on, and use the same value for both designs.
- Implementation: `common.infrastructure.RequestTracing` (headers and HTTP task lines) and
  `TaskLog` (the line format), installed by every `*App`.

## 11. Remaining dependencies

Replicating the application services does not remove these dependencies; their failure is part of
the fault tests (tools: `devops/chaos/`, owner P5; runs: P6) and is reported, never hidden:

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
