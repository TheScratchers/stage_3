## 4. Fault tolerance

### 4.1 Method

Faults are injected on purpose on the lab cluster with the tools of `devops/chaos/`, while a client
keeps querying through the gateway:

- `chaos.sh` crashes (`docker kill`), stops, freezes (`docker pause`) or recovers one container of a
  node and appends the event, with its time in milliseconds, to `chaos-events.csv`;
- `probe.sh` sends `GET /api/search` every 0.2 s and records every answer, its status and its
  latency, plus a summary with the failures and the longest outage;
- `drain.sh` empties the failover broker after a failback (section 3.4);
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

### 4.2 Scenarios

| # | Fault | Expected behaviour | Client failures / longest outage | Integrity | Run id |
|---|---|---|---|---|---|
| 1 | Crash of a search worker | Consul marks it critical, the gateway stops routing to it and retries the request in flight on another instance | A: 0 non-2xx in 1,119 routed requests. B: 1 `500` (from `n3`, at the moment of the crash) in 844 | Not checked (search only) | `20261211_design-a_3nodes_search_r1`, `20261211_design-b_3nodes_search_r1` |
| 2 | Freeze of a search worker | The process still accepts connections but answers nothing: a request sent to it waits for the gateway's 10 s read timeout before it is retried on another instance, until Consul's check (every 2 s, 1 s timeout) marks it critical and the gateway stops routing to it | 1 computer. A: 0 of 207 failed; one request waited 10 s and was retried. **B: 12 of 144 failed, outage 28.7 s** (see 4.4.1) | A and B: no data change (search-only fault) | `20261213_design-a_1node-3workers_freeze_r1`, `20261213_design-b_1node-3workers_freeze_r1` |
| 3 | Crash of a crawler during a crawl | Its open transaction is dropped and the request is redelivered to the crawler that inherits the group; no book is lost | Lab: covered by scenario 6 (the crawler of `n2` dies with its node during a synchronous load), 0 failures. 1 computer (worker killed while the crawl queue held the corpus): A and B 0 client failures (B r1: one HTTP 500) | Lab: INTACT. 1 computer: **A r1: 2 books never downloaded, their redelivered requests poison-acked into the DLQ** (4.4.1); A r2, B r1, B r2 INTACT | Lab: see scenario 6. 1 computer: `20261213_design-{a,b}_1node-3workers_worker-during-load_r{1,2}` |
| 4 | Crash of an indexer during indexing | The unacknowledged `BookDownloaded` is redelivered to another indexer | Lab: covered by scenario 6 (the indexer of `n2` dies with its node); the load ended with 20 books indexed and 0 failed. 1 computer: **not exercised**, no index update was in flight on the crashed worker | Lab: INTACT | Lab: see scenario 6. 1 computer: same runs as 3 |
| 5 | Crash of the `n1` broker and recovery | Clients move to `n2` and back; `drain.sh` moves what was left on `n2` | **Not executed** (4.4.2) | — | — |
| 6 | Loss of a whole node (`n2`) during a load | Search keeps answering from the other nodes; every book still has a readable replica | A: 0 / 327 and 0 / 283 (r2), no outage. B: 0 / 260, no outage | A and B: `after` INTACT, 20 books, 0 lost, 0 dead letters; load ended with 20 indexed, 0 failed | `20261211_design-a_3nodes_node-during-load_r1`, `_r2`, `20261211_design-b_3nodes_node-during-load_r1` |
| 7 | Loss of one Consul server | Quorum holds; routing keeps changing | Not run on its own (4.4.2). In the lab, the Consul server of `n2` went down with its node in scenario 6 and routing kept changing (0 client failures); in scenario 9 two servers were lost at once | See scenarios 6 and 9 | Lab: see scenarios 6 and 9 |
| 8 | Crash of the gateway | The public API is down until it returns; the workers are unaffected | 1 computer. A: outage 30.0 s (15 of 143 failed), B: 31.2 s (13 of 136); direct probe to a worker 0 failures in both | INTACT before and after in both | `20261213_design-a_1node-3workers_gateway_r1`, `20261213_design-b_1node-3workers_gateway_r1` |
| 9 | Loss of two nodes at once (`n2` and `n3`, limit test) | Search keeps answering from `n1` while it holds the data; books held only on the lost nodes are unreadable until they return | A: 5 / 231, longest outage 2.6 s. B: 8 / 214, longest outage 10.2 s | A: `after` INTACT, same answers as the baseline. B: 0 books lost from the datalake, but only 10 of 20 books searchable and 4 of 20 searches as the baseline, also after recovery | `20261211_design-a_3nodes_two-nodes_r1`, `20261211_design-b_3nodes_two-nodes_r1` |

The probe failures of the lab scenarios come from `probe-search-summary.txt` (`GET /api/search?q=whale`
every 0.2 s through the gateway on `n1`); scenario 1 counts the answers of `route-search.csv`.
Scenarios 2, 3/4 and 8 were also run on one computer after the lab session ended (section 4.4.1); those
runs show the mechanisms, not tolerance to the loss of a machine. Scenario 5 was not run (4.4.2).

Scenario 8 is the known single point of failure (cluster contract, section 11). It is measured and
reported, not hidden.

### 4.3 Integrity checks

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

### 4.4 Results

All runs are from the lab session of 2026-12-11 on three class computers (`n1` to `n3`, 8 CPUs and
16 GB each, Docker 29.4.1; `benchmarks/results/hosts/`), with one worker per node and the 20-book
corpus. Before every fault `verify.sh before` was INTACT. The only difference from the fixed corpus,
in every check, is the capitalisation of one title in an OpenAPI example ("Frankenstein; or, The
modern Prometheus"); it is not caused by any fault.

**Baseline and task distribution.** The node-by-task matrix (`task-matrix.csv`) shows every role
working on every node. In design A each node ingested 6 or 7 books and indexed 12 to 14 (the corpus
was loaded twice, at 13:44 and 15:20 UTC, so 40 index tasks; see 2.4), and searches were spread over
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
still searchable with the same answers (video 1:48–3:07). After the recovery both designs were INTACT (video 3:07–4:21) and the load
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
#### 4.4.1 Single-computer runs (scenarios 2, 3/4 and 8)

We lost lab time before these scenarios were run, so they were run on **one computer**
(`benchmarks/results/hosts/host-single-20261213.txt`, 24 logical CPUs, 32 GB RAM). Each design ran as node
`n1` with three workers (`CLUSTER_NODES=n1 WORKERS_PER_NODE=3`), and the gateway, one broker and one Consul
server ran on the same computer. The script is `devops/chaos/single-computer/scenario.sh` and the run ids contain
`1node-3workers`.

These runs show that the mechanisms work: detection, rerouting and redelivery. They **do not** show tolerance to
the loss of a machine, and they are not lab results. Three things differ from the lab:

- every worker has the same address, so a fault affects one process, never a computer;
- `DATALAKE_REPLICAS=1`, because a second worker on the same computer is not a replica. While a worker is down,
  the books only it holds are `INACCESSIBLE`; that is temporary, not lost;
- `Propagation.java` matches instances by host, so it cannot tell the workers apart.
  `devops/chaos/single-computer/route-by-port.sh` does the same measurement by port.

| Scenario | Design A | Design B | Run ids (`benchmarks/results/`) |
|---|---|---|---|
| 2. Freeze of a search worker (`docker pause` of `n1-w2`, 30 s) | 207 requests, **0 failures**. Consul critical after 1.2 s; the one request in flight waited the 10 s read timeout and was retried on w1 | 144 requests, **12 failures, outage 28.7 s**. Consul critical after 2.2 s, but every search instance hung | `20261213_design-a_1node-3workers_freeze_r1`, `20261213_design-b_1node-3workers_freeze_r1` |
| 3/4. Crash of a worker (`docker kill` of `n1-w2`: crawler, indexer and search) while the crawl queue holds the corpus | r1: 1010 requests, 0 failures; **2 books (74, 174) never downloaded, requests in DLQ**. r2: 112 requests, 0 failures, INTACT after | r1 (fault too late, 18 books already in): 1 failure (HTTP 500), INTACT after. r2: 113 requests, 0 failures, INTACT after; Hazelcast `size:3→2→3` | `20261213_design-{a,b}_1node-3workers_worker-during-load_r{1,2}` |
| 8. Crash of the gateway (30 s) | Outage **30.0 s**, first 200 0.4 s after the restart; direct probe to w1: 0 failures | Outage **31.2 s**, first 200 0.3 s after the restart; direct probe to w1: 0 failures | `20261213_design-a_1node-3workers_gateway_r1`, `20261213_design-b_1node-3workers_gateway_r1` |

**Freeze in design B.** Freezing w2 also freezes its Hazelcast member, which owns partitions of the index.
A paused member keeps its connections open, so Hazelcast does not remove it until the heartbeat timeout,
and that timeout keeps its default of 60 s (`hazelcast.max.no.heartbeat.seconds` is not set). For the whole
30 s freeze the membership stayed at `size:3`. The searches of w1 and w3 waited on the partitions of w2,
and the client saw no service. Taking w2 out of Nginx (Consul did it after 2.2 s) does not help, because
the data the other instances need is still on w2. A crashed member is different: its connections close
and it leaves at once (`worker-during-load_r2`). Design A does not have this problem, because each search
instance reads its own copy of the index. Lowering the heartbeat timeout would shorten the outage but not
remove it; we did not test it.

**Redelivery of crawl requests (A r1).** w2 held the requests of books 74 and 174 in its open transaction
when it was killed, and the broker redelivered them to w1 and w3. Both crawlers rejected every redelivery:
the ActiveMQ client logged `suppressing duplicate delivery on connection, poison acking` 8 times, and after
5 attempts the requests went to `ActiveMQ.DLQ`. Both requests had been accepted with `202` and a `task_id`,
and neither was completed. No stored book was lost, and the requests stay in the DLQ, so they can be queued
again. The crawler and broker are the same in both designs, so this is not a difference between A and B. In
the other three runs w2 held no request at the crash, so the path was not exercised. The lab runs did not
exercise it either: `load-corpus.sh` uses the synchronous `POST /ingest`. We report it as an observed failure
of section 7.1 of the cluster contract (`documents/cluster.md`), with one occurrence. Its cause in the client configuration is still to be found.

**Indexer takeover (scenario 4)** was not observed: in no run did the crashed worker hold an index update.

**HTTP 500 at a crash in design B (B r1).** The search of w3 answered one request with 500 at the moment
the member of w2 died. At the time of the runs Nginx retried only `error timeout http_502 http_503`, so
the client received it; the same happened once in the lab (scenario 1, design B). After the runs the
gateway was changed to retry a `500` on another instance too (`proxy_next_upstream ... http_500`,
`devops/builds/gateway/nginx.conf.ctmpl`). The change was checked with a stand-alone Nginx, but the fault
runs were not repeated with it.

#### 4.4.2 Scenarios not executed on their own: 5 (broker failover) and 7 (loss of a Consul server)

They need more than one computer, and the lab session in which they were planned was lost.

- **5.** Failover needs the two brokers of `BROKER_NODES` on different nodes. `node-up` starts one node per
  computer, and both brokers would use the same ports. Changing the deployment for the test would no longer
  test the deployed system.
- **7.** One computer runs a single Consul server (`-bootstrap-expect=1`). Stopping it removes all of
  Consul, which is the opposite of the case to test: losing one of three servers and keeping the majority.

Scenario 5 has not been run, and the report makes no claim about it. Scenario 7 was not run on its
own, but the lab node losses took Consul servers down with them: one in scenario 6, where routing kept
changing with no client failure, and two in scenario 9.

### 4.5 Known limits

- The gateway on `n1` is a single instance (scenario 8).
- With two Consul servers lost, routing stops changing until quorum returns, but Nginx keeps its
  last upstream.
- Losing both nodes that hold a book makes it unreadable until it is ingested again.
- In design B, losing two Hazelcast members at once loses the index partitions held only by them
  (scenario 9); a backup count of 2 would survive it at the cost of a third copy in memory.
- Design B: a frozen (not crashed) indexer stops search on every instance until it answers again or Hazelcast's
  heartbeat timeout (default 60 s) removes it (4.4.1).
- A crawl request redelivered after its crawler died was poison-acked into the DLQ once (4.4.1); its cause is still open.
