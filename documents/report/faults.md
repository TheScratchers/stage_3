## 5. Fault tolerance

### 5.1 Method

Faults are injected on purpose on the lab cluster with the tools of `devops/chaos/`, while a client
keeps querying through the gateway:

- `chaos.sh` crashes (`docker kill`), stops, freezes (`docker pause`) or recovers one container of a
  node and appends the event, with its time in milliseconds, to `chaos-events.csv`;
- `probe.sh` sends `GET /api/search` every 0.2 s and records every answer, its status and its
  latency, plus a summary with the failures and the longest outage;
- `drain.sh` empties the failover broker after a failback (section 4.4);
- the task log lines (`task=ingest|index|search … worker=… node=… outcome=…`) and the node monitor
  show which node did each task and what each node used. `devops/evidence/` turns them into the
  node-by-task matrix (`collect-logs`, `TaskMatrix.java`);
- `RouteProbe.java` and `Propagation.java` (`devops/evidence/`) record which instance answers every
  50 ms and compute, for each fault of `chaos-events*.csv`, how long the gateway took to stop routing
  to the instance that left and to start routing to the one that came back. Its timeout is 12 s,
  above the gateway's 10 s read timeout, so a frozen instance is recorded; `probe.sh` gives up after
  2 s and counts the same request as a failure. The clocks of the nodes must be synchronised before
  the run, because the times compare the node that injects the fault with the one that probes.

Every run has an id, and its files are in `benchmarks/results/<run id>/`. Availability (what the
client sees) and integrity (whether data was lost or duplicated) are reported separately.

### 5.2 Scenarios

| # | Fault | Expected behaviour | Client failures / longest outage | Integrity | Run id |
|---|---|---|---|---|---|
| 1 | Crash of a search worker | Consul marks it critical, the gateway stops routing to it and retries the request in flight on another instance | TO FILL | TO FILL | TO FILL |
| 2 | Freeze of a search worker | The process still accepts connections but answers nothing: a request sent to it waits for the gateway's 10 s read timeout before it is retried on another instance, until Consul's check (every 2 s, 1 s timeout) marks it critical and the gateway stops routing to it | TO FILL | TO FILL | TO FILL |
| 3 | Crash of a crawler during a crawl | Its open transaction is dropped and the request is redelivered to the crawler that inherits the group; no book is lost | TO FILL | TO FILL | TO FILL |
| 4 | Crash of an indexer during indexing | The unacknowledged `BookDownloaded` is redelivered to another indexer | TO FILL | TO FILL | TO FILL |
| 5 | Crash of the `n1` broker and recovery | Clients move to `n2` and back; `drain.sh` moves what was left on `n2` | TO FILL | TO FILL | TO FILL |
| 6 | Loss of a whole node (`n2`) | Search keeps answering from the other nodes; every book still has a readable replica | TO FILL | TO FILL | TO FILL |
| 7 | Loss of one Consul server | Quorum holds; routing keeps changing | TO FILL | TO FILL | TO FILL |
| 8 | Crash of the gateway | The public API is down until it returns; the workers are unaffected | TO FILL | TO FILL | TO FILL |

Scenario 8 is the known single point of failure (cluster contract, section 11). It is measured and
reported, not hidden.

### 5.3 Integrity checks

`devops/chaos/verify.sh` runs before the fault (`before`), while it lasts (`during`) and after the
recovery (`after`), and writes `integrity-<label>.csv` and `.txt` in the run directory. It checks:

- that every book of the corpus is held by `DATALAKE_REPLICAS` crawlers (`GET /documents/{id}` on
  every crawler) and that every copy has the SHA-256 recorded before the fault. A book is `OK`,
  `UNDER_REPLICATED`, `INACCESSIBLE` (only on a node that does not answer: temporary), `CORRUPT` or
  `LOST` (every crawler answered and none holds it: permanent loss);
- that search sees every book through the gateway (`GET /api/books/{id}`) and gives the same answer
  as before the fault to the searches of `corpus-search.json` (the queries and `book_id`s of the
  integration tests); before the fault, their differences from the fixed corpus are listed;
- the messages left in `crawl.requests`, `books.downloaded` and `ActiveMQ.DLQ` of each broker: work
  not done yet, and work given up after its retries.

The task log is checked apart: one `ok` line per book for `ingest` and `index`. Retries appear as
`failed` followed by `ok`; `duplicate` marks a re-announcement, not a second download.

### 5.4 Results

TO FILL after the lab runs: one paragraph per scenario with what was observed, the probe summary
and anything that differed from the expected behaviour.

### 5.5 Known limits

- The gateway on `n1` is a single instance (scenario 8).
- With two Consul servers lost, routing stops changing until quorum returns, but Nginx keeps its
  last upstream.
- Losing both nodes that hold a book makes it unreadable until it is ingested again.
