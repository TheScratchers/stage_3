## 5. Comparative benchmark of the index designs

### 5.1 Method

The question is which index design serves this search engine better on a small cluster: Design A,
where every search instance keeps a local SQLite copy that pulls the changes of the indexers, or
Design B, one distributed index in Hazelcast held by the indexers and read by the search instances
as clients. Both designs run the same images, the same crawlers, datalake and broker, the same
tokenizer and the same query set; only `INDEX_BACKEND` changes. Differences between them therefore
come from the index, which the ingestion rate, measured in both designs, is expected to confirm.

**Configurations.** The study was designed for one, two and three lab computers. The lab time for it was
lost, so the runs reported here were made on **one computer**, and what they vary is the number of
workers on it. They measure *process scaling*; none of them measures physical scaling:

| Config | Computers | Workers (one crawler, one indexer and one search each) | Status |
|---|---|---|---|
| `1node` | 1 | 1 | Run. Baseline |
| `1node-2w` | 1 | 2 | Run. Process scaling |
| `1node-3w` | 1 | 3 | Run. Process scaling |
| `2nodes`, `3nodes` | 2, 3 | 1 per computer | **Not run.** Physical scaling |
| `3nodes-2w` | 3 | 2 per computer | **Not run.** Process scaling on three computers |

**Hardware.** One computer with 24 logical CPUs and 32 GB of memory, Docker 29.8.1 on WSL2 with 16 GB
assigned to it (`benchmarks/results/hosts/host-single-20261213.txt` and `monitor-n1.txt` of each run).
The load client, the corpus mirror, the gateway, the broker and Consul run on the same computer.

Every worker runs the three roles. The settings are the same in every run: `-Xmx1g` per JVM,
two indexing consumer threads, `DATALAKE_REPLICAS=1`, `HAZELCAST_BACKUP_COUNT=1`, and
`TASK_LOG_SEARCH=false` in both designs, so that writing one log line per query does not weigh on
the search latency (section 10 of the cluster contract asks to state it). On one computer the
backup setting has no effect: Hazelcast is configured to keep the backup of a partition on another host
(`HOST_AWARE`), and all the members have the same address. Design B therefore ran **without index
backups**, and its figures do not include their cost.

**Corpus.** 300 fixed Project Gutenberg books (`samples/bench-books.txt`, 161 MB of raw text, from
20 KB to 8.3 MB per book): the 20 books used since Stage 1 and the first English texts of the
Gutenberg catalog that the crawler accepts. The 20 books alone index in a few seconds, too little to
measure a rate. The books are served to the crawlers from a local mirror on n1, checked against
committed SHA-256 sums, so the network to gutenberg.org is not part of any measurement and every run
reads the same bytes.

**Measurements.** All of them are taken by `benchmarks/cluster/run-pair.sh` from the computer that
drives the load, in this order, on a cluster started empty:

| Measurement | How | Completion point |
|---|---|---|
| Ingestion rate | The 300 books queued with `POST /crawl/{id}`, spread over the crawlers | Every book is in the shared ingestion log |
| Indexing rate | Books indexed per second, from the first request (it includes the ingestion it waits for) | The indexers count the whole corpus: the sum of their counts in A, where each indexer counts its own books, the largest in B, where each sees the whole index |
| Search under indexing | Load client through the gateway, 8 clients, during the first 30 s of indexing | Fixed window |
| Query equivalence | The answers to the query set of the integration tests through the gateway, compared between the two designs of the pair; only the `indexed_at` and `index_updated_at` timestamps may differ | All answers identical |
| Search at rest | Load client through the gateway, closed loop, 1, 2, 4, 8, 16 and 32 clients, 10 s warm-up and 30 s measured per level: throughput, mean, p50, p95, p99 and maximum latency, errors | Fixed window |
| Freshness | For each of the 20 sample books, `POST /index/update/{id}` on one indexer, then `GET /books/{id}` on every search instance (by its own port, not through the gateway) every 20 ms until it serves the new `indexed_at` | The last instance that serves it |
| Resources | The node monitor on every node, with the run id: CPU and memory of every process, including Consul, Nginx, the brokers and the monitor itself | — |

Freshness is timed entirely on the computer that runs the test, from the response of the update
(returned after the commit) to the first poll that sees it, so the clocks of the nodes do not need to
agree. Its resolution is the 20 ms poll interval.

Query equivalence is checked before speed is compared, on the same logical index state (the 300
books), as section 12 of the cluster contract requires: a faster design that answers differently
would not be comparable.

**Pairing and repetitions.** In each pair A and B run one after the other on the same computer, each
from an empty node (`node-down` with `REMOVE_DATA=1`, then `node-up`). The design of the study is three
repetitions in alternating order; **one was run** (r1, always A then B). The tables therefore show
single measurements, with no spread between runs, and an effect of the order cannot be separated from
an effect of the design. `benchmarks/cluster/run-single-computer.sh` runs the three pairs. The directory
of each run in `benchmarks/results/` holds the exact command and settings, the host description and
every raw file.

### 5.2 Limits of the method

- The load client, the mirror and the infrastructure share the CPUs with the workers. At 16 and 32
  clients the computer is close to 100% CPU in almost every run, so those levels compare the cost of a
  query in each design more than the capacity of a deployment.
- The load is a closed loop: each client sends a query when the previous one is answered. The faster
  design therefore receives more queries, and works more, in the same window.
- Search under indexing uses a fixed 30 s window from the start of the batch. If indexing ends
  earlier, part of the window measures an index at rest; the run records a warning.
- No configuration says how either design behaves with more computers, and Design B ran without index
  backups in all of them. Recovery after a node loss is measured in the fault tests.
- Throughput is measured in books per second, the same unit in both designs. The size of each book
  varies 400 times, so rates of different corpora are not comparable; the corpus is fixed for that
  reason.
- The study has a baseline and two scaling configurations, one fewer than the minimum of three it was
  planned with, and one repetition of each. Small differences between designs or configurations are not significant.

### 5.3 Results

| Config | Design A | Design B |
|---|---|---|
| `1node` | `20261213-1558_design-a_1node_r1` | `20261213-1603_design-b_1node_r1` |
| `1node-2w` | `20261213-1610_design-a_1node-2w_r1` | `20261213-1615_design-b_1node-2w_r1` |
| `1node-3w` | `20261213-1620_design-a_1node-3w_r1` | `20261213-1625_design-b_1node-3w_r1` |

The answers of A and B to the query set were identical in the three pairs (`equivalence.txt`:
`EQUIVALENT`), and no search request failed in any run. B/A is the ratio of the two designs in the same
pair.

**Ingestion and indexing** of the 300 books, with 8 search clients during the first 30 s:

| Config | A: ingested docs/s | B: ingested docs/s | A: indexed books/s | B: indexed books/s | Indexing B/A | A: total (s) | B: total (s) |
|---|---|---|---|---|---|---|---|
| `1node` | 6.8 | 10.8 | 6.8 | 10.8 | 1.58 | 44.1 | 27.9 |
| `1node-2w` | 10.3 | 16.8 | 10.2 | 10.5 | 1.03 | 29.4 | 28.6 |
| `1node-3w` | 13.4 | 16.0 | 13.1 | 11.0 | 0.83 | 22.9 | 27.4 |

- In Design A the indexers finished at most 0.5 s after the last book was stored. Indexing waited for
  ingestion, so its rate is a lower bound of what the indexers of A can do.
- In Design B that is also true with one worker. With two and three workers ingestion was faster than
  indexing: when the last book was stored, 165 and 184 of the 300 books were indexed. The rate stayed
  between 10.5 and 11.0 books/s in the three configurations: adding workers on the same computer did
  not make Design B index faster.
- Ingestion was expected to be the same in both designs, because the crawlers, the datalake and the
  broker are the same. It was faster in B in the three pairs. The search load of the first 30 s does not
  explain it: with one worker, A stored its last 77 books after that load had ended, and still took
  about 14 s; the last 77 books of B took about 5 s. Two explanations remain open: A always ran first,
  when the books of the mirror may not have been in the disk cache, and A writes its databases to the
  disk that also holds the datalake. **The comparison of ingestion and indexing rates is inconclusive.**

**Search at rest**, 30 s per level:

| Config | Clients | A: queries/s | A: mean (ms) | A: p95 (ms) | A: max (ms) | B: queries/s | B: mean (ms) | B: p95 (ms) | B: max (ms) | Queries/s B/A |
|---|---|---|---|---|---|---|---|---|---|---|
| `1node` | 1 | 664 | 1.5 | 2.0 | 56.3 | 432 | 2.3 | 3.1 | 8.2 | 0.65 |
| `1node` | 2 | 1406 | 1.4 | 2.0 | 7.4 | 715 | 2.8 | 3.9 | 11.0 | 0.51 |
| `1node` | 4 | 2763 | 1.4 | 2.0 | 5.7 | 849 | 4.7 | 6.9 | 15.6 | 0.31 |
| `1node` | 8 | 4794 | 1.7 | 2.3 | 9.5 | 918 | 8.7 | 12.9 | 23.3 | 0.19 |
| `1node` | 16 | 7465 | 2.1 | 3.0 | 10.9 | 955 | 16.7 | 22.3 | 40.9 | 0.13 |
| `1node` | 32 | 8307 | 3.9 | 6.9 | 33.7 | 975 | 32.8 | 40.8 | 64.9 | 0.12 |
| `1node-2w` | 1 | 597 | 1.7 | 2.3 | 19.0 | 494 | 2.0 | 2.7 | 7.3 | 0.83 |
| `1node-2w` | 2 | 1299 | 1.5 | 2.0 | 11.5 | 957 | 2.1 | 2.9 | 9.9 | 0.74 |
| `1node-2w` | 4 | 2542 | 1.6 | 2.2 | 6.0 | 1567 | 2.6 | 3.8 | 10.9 | 0.62 |
| `1node-2w` | 8 | 4421 | 1.8 | 2.5 | 7.5 | 2610 | 3.1 | 4.9 | 14.5 | 0.59 |
| `1node-2w` | 16 | 6880 | 2.3 | 3.2 | 11.6 | 3905 | 4.1 | 7.0 | 20.0 | 0.57 |
| `1node-2w` | 32 | 7816 | 4.1 | 7.3 | 37.4 | 5272 | 6.1 | 10.1 | 31.4 | 0.67 |
| `1node-3w` | 1 | 584 | 1.7 | 2.3 | 21.9 | 496 | 2.0 | 2.8 | 6.9 | 0.85 |
| `1node-3w` | 2 | 1183 | 1.7 | 2.4 | 8.0 | 944 | 2.1 | 3.1 | 8.3 | 0.80 |
| `1node-3w` | 4 | 2448 | 1.6 | 2.2 | 7.3 | 1508 | 2.6 | 4.3 | 50.2 | 0.62 |
| `1node-3w` | 8 | 4299 | 1.9 | 2.6 | 8.0 | 2904 | 2.8 | 4.2 | 15.7 | 0.68 |
| `1node-3w` | 16 | 5866 | 2.7 | 4.0 | 21.1 | 4194 | 3.8 | 6.2 | 22.6 | 0.71 |
| `1node-3w` | 32 | 6681 | 4.8 | 8.7 | 52.1 | 5039 | 6.3 | 10.9 | 43.8 | 0.75 |

- Design A answered more queries per second with lower mean and p95 latency at every level of every
  configuration. The distance is largest with one worker (8.5 times at 32 clients) and smaller with
  two and three (1.5 and 1.3 times).
- More workers did not raise the throughput of A: it fell from 8307 to 6681 queries/s at 32 clients.
  The computer was already at 97% CPU with one worker (`client-resources.csv`), so the added processes
  only shared the same CPUs. This says nothing about adding computers.
- Design B with one worker stopped at about 950 queries/s from 16 clients on, with the computer at 50%
  CPU, so something other than CPU limited it. With two workers it reached 5272. One possible cause is
  the single connection between the only search instance and the only member; it was not tested. The
  third worker added nothing at 32 clients, with the CPU at 98%.
- The read paths are the likely reason for the difference. A search instance of A reads its local SQLite
  copy. In B it asks the members for the postings of the term, then for the record of every book that
  contains it, and ranks them afterwards. The time of each step was not measured.

**Search under indexing**, 8 clients, first 30 s of the load:

| Config | A: queries/s | A: mean (ms) | A: p95 (ms) | A: max (ms) | B: queries/s | B: mean (ms) | B: p95 (ms) | B: max (ms) |
|---|---|---|---|---|---|---|---|---|
| `1node` | 4793 | 1.7 | 2.6 | 169.1 | 1541 | 5.2 | 12.3 | 189.3 |
| `1node-2w` | 3465 | 2.3 | 4.1 | 167.7 | 660 | 12.1 | 37.0 | 250.0 |
| `1node-3w` | 3032 | 2.6 | 5.3 | 174.8 | 391 | 20.5 | 72.2 | 345.3 |

With more workers the p95 latency of B grew from 12.3 to 72.2 ms, while in A it grew from 2.6 to 5.3 ms.
A likely reason is that in B the members that answer the queries are the indexers, which are writing the
postings at the same time, while in A the search instances have their own copy. In every run except A with one worker indexing
ended between 0.6 and 7.1 s before the window did, so a part of it measures an index at rest.

**Freshness**, until the last search instance served the update (20 updates):

| Config | A: p50 (ms) | A: p95 (ms) | A: max (ms) | B: p50 (ms) | B: p95 (ms) | B: max (ms) |
|---|---|---|---|---|---|---|
| `1node` | 72 | 164 | 165 | 2 | 4 | 13 |
| `1node-2w` | 102 | 253 | 286 | 2 | 4 | 6 |
| `1node-3w` | 108 | 170 | 219 | 3 | 5 | 6 |

This is the clear advantage of B: an update can be read when the write returns, and all its values are
below the 20 ms poll interval, so they mean "at the first poll". In A the copies have to pull the change,
which took about 0.1 s in the median and under 0.3 s in the worst case.

**Resources** of the worker containers over the whole run (CPU and memory: sum of the means of the
workers, 100% is one logical CPU; sent: network traffic leaving the workers):

| Config | A: CPU (%) | B: CPU (%) | A: memory (MB) | B: memory (MB) | A: sent (GB) | B: sent (GB) |
|---|---|---|---|---|---|---|
| `1node` | 479 | 459 | 1047 | 1332 | 2.8 | 9.6 |
| `1node-2w` | 542 | 960 | 1983 | 3039 | 2.6 | 39.1 |
| `1node-3w` | 561 | 1014 | 3305 | 3937 | 2.5 | 39.6 |

A used less memory in every configuration, although each of its search instances keeps a complete copy,
because that copy is on disk; the index of B is in the heap of the indexers, here without backups. With
two and three workers B used about 1.8 times the CPU of A and sent 15 to 16 times more data, while
answering fewer queries. The gateway, the broker and Consul are in `resources-summary-n1.csv`.
The monitor does not measure disk use, so the disk cost of the copies of A is not reported.

Recovery is measured in the fault tests (`faults.md`).

### 5.4 Decision

For the tested workload, a corpus that fits on every node, many more queries than updates, and
updates that may take a fraction of a second to appear, **we would choose Design A**:

| Criterion | Better | Evidence |
|---|---|---|
| Search throughput and latency at rest | A | 1.3 to 8.5 times the throughput at 32 clients, lower p95 at every level |
| Search latency while indexing | A | p95 of 2.6 to 5.3 ms against 12.3 to 72.2 ms |
| Freshness | B | p50 of 2 to 3 ms against 72 to 108 ms |
| Memory and network | A | Less memory in the three configurations; B sent 3 to 16 times more data |
| CPU | A with two and three workers | Similar with one worker; B used 1.8 times more with two and three |
| Indexing rate | Inconclusive | B/A from 1.58 to 0.83, with ingestion as the limit in A |
| Loss of two of the three nodes | A | Index complete in A; 10 of 20 books searchable in B (`faults.md`, scenario 9) |
| Search worker frozen for 30 s | A | No failed request in A; outage of 28.7 s in B (`faults.md`, 4.4.1) |

Design B would be the choice if an update had to be visible as soon as it is confirmed, or if the index
did not fit on every node.

The decision is supported by one repetition on one computer. The network between computers, which
Design B crosses on its reads and Design A does not, was not part of the measurement, and neither was
the cost of the backups of B. Two experiments would resolve what is open:

- `run-pair.sh` with `2nodes` and `3nodes` on three computers, for physical scaling and the backups.
- Repetitions r2 (B then A) and r3, for the spread between runs and the order effect on ingestion, plus
  a run of the batch without search load.
