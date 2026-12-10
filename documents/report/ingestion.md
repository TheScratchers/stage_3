## 4. Distributed ingestion and datalake

### 4.1 Crawl work queue

Books to crawl wait in the persistent ActiveMQ queue `crawl.requests`. `POST /crawl/{book_id}` on
any crawler queues one and answers `202` with a `task_id` at once. The download happens later on
whichever crawler takes the request.

- **Claim.** Every crawler runs `CRAWLER_WORKERS` consumer threads with prefetch 1 (competing
  consumers), so the broker gives each request to exactly one crawler and an idle crawler of any
  node takes the next one. Requests carry `JMSXGroupID=book-<id>`: two requests for the same book
  go to the same crawler, one after the other, so a book is never downloaded twice at once.
- **Acknowledgement.** Each consumer uses a transacted session and commits only after the book is
  stored, replicated, recorded and announced. A book that Gutenberg does not have (`404`) is also
  committed, because retrying cannot help.
- **Retry.** Any other failure rolls the session back, and so does the death of the crawler, whose
  open transaction the broker drops with its connection. The broker redelivers the request up to
  5 times and then moves it to `ActiveMQ.DLQ`, where it stays as evidence.
- **Workers do not die.** A broker error inside a worker (a failed commit, a broken session) makes
  it open a new session and go on. While any worker has no session, the crawler is not ready.

### 4.2 Datalake replication

A document is announced only after `DATALAKE_REPLICAS = 2` nodes hold it complete.

1. The crawler that downloads a book writes the header and the body to its own datalake. Each file
   is written to a temporary file and renamed, so it is either absent or complete.
2. It sends the book with `PUT /documents/{book_id}` to the crawler of another node and waits until
   that node has stored it. Candidates are the crawlers that are ready in Consul, one per node (a
   second worker on the same computer does not count). Nodes are tried in an order that depends on
   the book (highest random weight), which spreads the books evenly; a node that fails is skipped.
3. Only then is the book recorded as available and `BookDownloaded` published, with `locations`:
   the `host:port` of every crawler that holds it.

If not enough nodes can store the book, nothing is recorded or published: `POST /ingest` answers
`503`, and a queued request is retried as in 4.1.

An indexer reads the book from its own disk when the files are on its node, and otherwise from the
first location that answers `GET /documents/{book_id}/header` and `/body`. So any indexer can take
any `BookDownloaded`, and a worker that takes the indexer role needs no copy of the datalake.

### 4.3 Shared ingestion log

Each crawler keeps its own `ingestion.db` with the books its node holds and their locations. The
cluster view is the union of them, built on demand:

- before downloading a book that it does not hold, a crawler asks the other crawlers
  (`GET /documents/{book_id}`). A book stored on any node is only announced again, never downloaded
  again;
- `GET /ingest/status` and `GET /ingest/list` answer for the whole cluster;
- the indexer's rebuild and `POST /index/update` merge every crawler's `GET /documents`.

A crawler that does not answer is skipped, since the other node that holds each of its books still
reports it. Nothing is copied in the background and there is no second database to keep in step.

### 4.4 Brokers

The two brokers (`n1` primary, `n2` failover) are independent: no network of brokers and no shared
store. Every client uses the same URL, `failover:(tcp://n1:61616,tcp://n2:61616)?randomize=false&priorityBackup=true`:

- `randomize=false` and `priorityBackup=true` keep every producer and consumer on the same broker.
  Clients use `n1`, move to `n2` only while `n1` is down, and return when it is back.
- A publisher that runs inside an HTTP request never blocks it. Its URL gains `timeout=3000`,
  `startupMaxReconnectAttempts=1` and `nested.connectionTimeout=3000`, so with no broker the request
  answers `503` within about 3 s per broker. We found that `timeout` alone does not cover opening a
  connection: with both brokers down, `Connection.start()` waited forever (seen in a thread dump).
- After a failback, the messages still queued on `n2` have no consumer. `devops/chaos/drain.sh`
  moves them to `n1`, committing on `n1` before removing them from `n2`. No message is lost; at
  worst one is delivered twice, which is harmless because ingestion and indexing are idempotent.
  A queue counts as drained when it has been empty for one second, so a message still waiting for
  its redelivery delay can be left behind; running `drain.sh` a second time moves it.

### 4.5 Measurements of this section

| Measurement | Value | Run id |
|---|---|---|
| Books ingested per minute, 1 crawler / 3 crawlers (queue, same corpus) | TO FILL | TO FILL |
| Extra time per book for the second replica | TO FILL | TO FILL |
| Datalake size per node with 2 replicas (books, MB) | TO FILL | TO FILL |
| Broker failover: `n1` crash → clients on `n2` | TO FILL | TO FILL |
| Broker failback: `n1` back → clients on `n1` | TO FILL | TO FILL |
| Messages drained from `n2` after failback | TO FILL | TO FILL |

### 4.6 Known limits

- A replica lost with a node's disk is not recreated: the book stays readable from the other node,
  but keeps a single copy, because ingesting it again finds it there and does not copy it.
- Peers are found in Consul. Without Consul no replica can be made, so a single machine runs with
  `DATALAKE_REPLICAS = 1`.
- Messages persisted on a broker that is down wait until it returns; they are delayed, not lost.
- (TO FILL after the lab runs: anything observed on the real cluster, with its run id.)
