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
| 1 | Crash of a search worker | Consul marks it critical, the gateway stops routing to it and retries the request in flight on another instance | A: 0 non-2xx in 1,119 routed requests. B: 1 `500` (from `n3`, at the moment of the crash) in 844 | Not checked (search only) | `20261211_design-a_3nodes_search_r1`, `20261211_design-b_3nodes_search_r1` |
| 2 | Freeze of a search worker | The process still accepts connections but answers nothing: a request sent to it waits for the gateway's 10 s read timeout before it is retried on another instance, until Consul's check (every 2 s, 1 s timeout) marks it critical and the gateway stops routing to it | Not run in the lab session | — | — |
| 3 | Crash of a crawler during a crawl | Its open transaction is dropped and the request is redelivered to the crawler that inherits the group; no book is lost | Not run on its own; covered by scenario 6, which kills the crawler of `n2` during a load | See scenario 6 | — |
| 4 | Crash of an indexer during indexing | The unacknowledged `BookDownloaded` is redelivered to another indexer | Not run on its own; covered by scenario 6, which kills the indexer of `n2` during a load | See scenario 6 | — |
| 5 | Crash of the `n1` broker and recovery | Clients move to `n2` and back; `drain.sh` moves what was left on `n2` | Not run in the lab session | — | — |
| 6 | Loss of a whole node (`n2`) during a load | Search keeps answering from the other nodes; every book still has a readable replica | A: 0 / 327 and 0 / 283 (r2), no outage. B: 0 / 260, no outage | A and B: `after` INTACT, 20 books, 0 lost, 0 dead letters; load ended with 20 indexed, 0 failed | `20261211_design-a_3nodes_node-during-load_r1`, `_r2`, `20261211_design-b_3nodes_node-during-load_r1` |
| 7 | Loss of one Consul server | Quorum holds; routing keeps changing | Not run on its own; the Consul server of `n2` was lost with the node in scenario 6 and routing kept changing | See scenario 6 | — |
| 8 | Crash of the gateway | The public API is down until it returns; the workers are unaffected | Not run in the lab session | — | — |
| 9 | Loss of two nodes at once (`n2` and `n3`, limit test) | Search keeps answering from `n1` while it holds the data; books held only on the lost nodes are unreadable until they return | A: 5 / 231, longest outage 2.6 s. B: 8 / 214, longest outage 10.2 s | A: `after` INTACT, same answers as the baseline. B: 0 books lost from the datalake, but only 10 of 20 books searchable and 4 of 20 searches as the baseline, also after recovery | `20261211_design-a_3nodes_two-nodes_r1`, `20261211_design-b_3nodes_two-nodes_r1` |

The probe failures in scenario 6 and 9 come from `probe-search-summary.txt` (`GET /api/search?q=whale`
every 0.2 s through the gateway on `n1`); scenario 1 counts the answers of `route-search.csv`.
Scenarios 2, 5 and 8 could not be run: the lab session ended before them.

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

All runs are from the lab session of 2026-12-11 on three class computers (`n1` to `n3`, 8 CPUs and
16 GB each, Docker 29.4.1; `benchmarks/results/hosts/`), with one worker per node and the 20-book
corpus. Before every fault `verify.sh before` was INTACT. The only difference from the fixed corpus,
in every check, is the capitalisation of one title in an OpenAPI example ("Frankenstein; or, The
modern Prometheus"); it is not caused by any fault.

**Baseline and task distribution.** The node-by-task matrix (`task-matrix.csv`) shows every role
working on every node. In design A each node ingested 6 or 7 books and indexed 12 to 14 (each book is
indexed on the two nodes whose crawlers hold it), and searches were spread over
the three nodes (1,527 / 859 / 1,505). In design B each node ingested 6 or 7 books and indexed 6 to
8, once each (`20261211_design-a_3nodes_r1`, `20261211_design-b_3nodes_r1`).

**Scenario 1 (search worker crash).** In design A no request failed while the worker of `n2` was
down, and it answered again 4.1 s after its restart. In design B the gateway never tried the crashed
instance again after the crash was recorded, and the instance answered again 4.3 s after its
restart. One request got a `500` from the search instance of `n3` at the moment of the crash; it
coincides with the indexer of `n2` leaving the Hazelcast cluster, while its partitions were being
moved to the other members. In both designs the first crash and restart of these runs happened
before the route probe was started, so `propagation.csv` shows `-1` (design A) and 282 s (design B)
for them: those rows are not measurements and only the second cycle is reported.

**Scenario 6 (node lost during a load).** With `n2` stopped as a whole node in the middle of the
load, the probe got every answer in both designs. During the fault, 8 books (A) and 7 books (B) were
under-replicated because the crawler of `n2` could not be reached, none was lost, and every book was
still searchable with the same answers. After the recovery both designs were INTACT and the load
had finished with 20 books indexed and 0 failed. In design B the Hazelcast cluster went from 3
members to 2 about 1 s before the crash was recorded (the node clocks differ by about 1 s) and back
to 3 about 2 s after the restart. The first design A run has no `after` check, so the repetition
(`_r2`) is the one cited for integrity.

**Scenario 9 (two nodes lost).** Design A kept answering from `n1` with 5 failed requests and a
longest outage of 2.6 s, while the gateway removed the two nodes; during and after the fault every
search gave the same answer as before, because every node of design A keeps a full copy of the
index. Design B kept the datalake intact (0 books lost) but lost part of the index: with the two
nodes down only 10 of the 20 books were searchable, and this did not change when the nodes came
back. This agrees with the configuration: every Hazelcast partition has one synchronous backup
(`HAZELCAST_BACKUP_COUNT=1`) on another host, so a partition whose primary and backup were both on
`n2` and `n3` is lost when both fail at once, and the returning members start empty. The longest
outage (10.2 s) is close to the gateway's read timeout of 10 s, which suggests a request already sent
to a stopped node waited for it before being retried. Restoring the index needs a re-index from the datalake, which still holds every book.
### 5.5 Known limits

- The gateway on `n1` is a single instance (scenario 8).
- With two Consul servers lost, routing stops changing until quorum returns, but Nginx keeps its
  last upstream.
- Losing both nodes that hold a book makes it unreadable until it is ingested again.
- In design B, losing two Hazelcast members at once loses the index partitions held only by them
  (scenario 9); a backup count of 2 would survive it at the cost of a third copy in memory.
