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
repetitions in alternating order, and the three were run: r1 and r3 with A first, r2 with B first.
`benchmarks/cluster/run-single-computer.sh` runs the three pairs of one round, and
`java benchmarks/cluster/Summarize.java benchmarks/results '^20261213-'` computes the median and range of
every measure (`benchmarks/results/summary-single-computer-20261213.md`, with the run id of every cell). The directory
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
  planned with, and three repetitions of each: enough to show the spread between runs, not for a
  statistical test. The report gives ranges, not confidence intervals, and small differences are not
  treated as significant.

### 5.3 Results

| Config | Round | Design A | Design B |
|---|---|---|---|
| `1node` | r1 | `20261213-1558_design-a_1node_r1` | `20261213-1603_design-b_1node_r1` |
| `1node` | r2 | `20261213-1637_design-a_1node_r2` | `20261213-1631_design-b_1node_r2` |
| `1node` | r3 | `20261213-1702_design-a_1node_r3` | `20261213-1707_design-b_1node_r3` |
| `1node-2w` | r1 | `20261213-1610_design-a_1node-2w_r1` | `20261213-1615_design-b_1node-2w_r1` |
| `1node-2w` | r2 | `20261213-1647_design-a_1node-2w_r2` | `20261213-1642_design-b_1node-2w_r2` |
| `1node-2w` | r3 | `20261213-1712_design-a_1node-2w_r3` | `20261213-1717_design-b_1node-2w_r3` |
| `1node-3w` | r1 | `20261213-1620_design-a_1node-3w_r1` | `20261213-1625_design-b_1node-3w_r1` |
| `1node-3w` | r2 | `20261213-1657_design-a_1node-3w_r2` | `20261213-1652_design-b_1node-3w_r2` |
| `1node-3w` | r3 | `20261213-1722_design-a_1node-3w_r3` | `20261213-1728_design-b_1node-3w_r3` |

No search request failed in any of the 18 runs. B/A is the ratio of the two designs in the same pair.

**Query equivalence.** 7 of the 9 pairs are `EQUIVALENT`. In `1node-3w` r2 and r3 the pair is
`NOT EQUIVALENT`: Design A answered with 299 and 298 books instead of 300 (`equivalence.txt`, and the
`total_books` of the filters in `equivalence-a.tsv`). The capture ran just after the indexers had
committed the 300 books, and the search instance that answered had not yet pulled the last one or two
changes from the other two indexers. That is the publication rule of Design A: a copy stays ready while
it lags less than `INDEX_MAX_LAG_SECONDS` (10 s), and `run-pair.sh` captures the answers without waiting
for the copies (`run-growing.sh` does wait, with `--searches`). The copies did catch up: in the load at
rest that followed, A and B returned the same totals for the 10 queries (`total` column of
`load-rest/raw.csv.gz` in both pairs). Design B answered the same in all 9 runs. The speed figures of
these two pairs are kept, but the load at rest started after only its 10 s warm-up, so those two pairs
are not a strict comparison on the same index state.

#### 5.3.1 Medians of the three rounds

**`1node` (baseline)**, median and range of the three rounds:

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 7.02 [6.81-7.68] | 10.6 [7.90-10.8] | 1.51x |
| Search during indexing, 8 clients | req/s | 4587 [4426-4793] | 1541 [1424-1676] | 0.32x |
| Search during indexing, 8 clients, p95 | ms | 2.79 [2.65-2.91] | 12.3 [10.4-12.9] | 4.61x |
| Search at rest, 1 client, p95 | ms | 2.02 [2.00-2.23] | 3.19 [3.09-3.25] | 1.53x |
| Search at rest, 8 clients | req/s | 4741 [4489-4794] | 921 [918-923] | 0.19x |
| Search at rest, 8 clients, p95 | ms | 2.34 [2.32-2.46] | 12.9 [12.7-12.9] | 5.53x |
| Search at rest, 32 clients | req/s | 8059 [7700-8307] | 963 [955-975] | 0.12x |
| Search at rest, 32 clients, mean | ms | 3.97 [3.85-4.15] | 33.2 [32.8-33.5] | 8.43x |
| Search at rest, 32 clients, p95 | ms | 7.02 [6.89-7.35] | 40.6 [39.6-40.8] | 5.65x |
| Search at rest, 32 clients, max | ms | 46.4 [33.7-67.5] | 58.2 [56.6-64.9] | 1.26x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 72.0 [71.0-75.0] | 2.00 [2.00-2.00] | 0.03x |
| Freshness, max | ms | 166 [165-168] | 5.00 [5.00-13.0] | 0.03x |
| Memory of the workers, peak sum | MB | 1228 [1146-1280] | 1572 [1499-1640] | 1.28x |
| Memory of all containers, peak sum | MB | 1637 [1551-1700] | 1980 [1942-2051] | 1.21x |

**`1node-2w` (process scaling)**, median and range of the three rounds:

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 10.2 [7.45-11.1] | 10.5 [10.5-10.5] | 1.03x |
| Search during indexing, 8 clients | req/s | 3465 [3462-3674] | 663 [660-711] | 0.19x |
| Search during indexing, 8 clients, p95 | ms | 4.07 [3.82-4.09] | 37.0 [35.7-38.5] | 9.06x |
| Search at rest, 1 client, p95 | ms | 2.26 [2.02-2.26] | 2.66 [2.60-2.72] | 1.21x |
| Search at rest, 8 clients | req/s | 4421 [4415-4659] | 2610 [2596-2624] | 0.59x |
| Search at rest, 8 clients, p95 | ms | 2.51 [2.39-2.53] | 4.91 [4.85-4.94] | 1.94x |
| Search at rest, 32 clients | req/s | 7816 [7328-7876] | 5208 [5133-5272] | 0.67x |
| Search at rest, 32 clients, mean | ms | 4.09 [4.06-4.37] | 6.14 [6.07-6.23] | 1.48x |
| Search at rest, 32 clients, p95 | ms | 7.64 [7.29-8.46] | 10.1 [10.1-10.5] | 1.32x |
| Search at rest, 32 clients, max | ms | 37.4 [25.4-38.8] | 31.4 [25.0-35.9] | 0.84x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 95.0 [74.0-102] | 2.00 [2.00-2.00] | 0.02x |
| Freshness, max | ms | 163 [163-286] | 5.00 [4.00-6.00] | 0.02x |
| Memory of the workers, peak sum | MB | 2234 [2196-2378] | 4015 [3992-4202] | 1.79x |
| Memory of all containers, peak sum | MB | 2650 [2614-2794] | 4434 [4431-4619] | 1.67x |

**`1node-3w` (process scaling)**, median and range of the three rounds:

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 8.39 [7.88-13.1] | 11.0 [11.0-11.6] | 1.31x |
| Search during indexing, 8 clients | req/s | 3032 [2622-3861] | 433 [391-509] | 0.13x |
| Search during indexing, 8 clients, p95 | ms | 5.33 [3.86-6.49] | 68.1 [60.3-72.2] | 13.5x |
| Search at rest, 1 client, p95 | ms | 2.25 [2.21-2.32] | 2.79 [2.69-2.97] | 1.20x |
| Search at rest, 8 clients | req/s | 4201 [4140-4299] | 2729 [2716-2904] | 0.66x |
| Search at rest, 8 clients, p95 | ms | 2.68 [2.57-2.70] | 4.52 [4.18-4.54] | 1.68x |
| Search at rest, 32 clients | req/s | 7322 [6681-7464] | 4900 [4829-5039] | 0.67x |
| Search at rest, 32 clients, mean | ms | 4.37 [4.28-4.79] | 6.53 [6.35-6.62] | 1.49x |
| Search at rest, 32 clients, p95 | ms | 8.40 [7.65-8.71] | 10.9 [10.9-11.0] | 1.30x |
| Search at rest, 32 clients, max | ms | 38.1 [29.1-52.1] | 39.4 [27.3-43.8] | 0.84x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 109 [108-116] | 2.00 [2.00-3.00] | 0.02x |
| Freshness, max | ms | 232 [219-270] | 5.00 [4.00-6.00] | 0.02x |
| Memory of the workers, peak sum | MB | 3415 [3307-3545] | 5428 [5365-5495] | 1.57x |
| Memory of all containers, peak sum | MB | 3834 [3728-3961] | 5839 [5802-5911] | 1.51x |

#### 5.3.2 Round r1 in detail

The tables below are the first round, A then B in every pair. The medians above agree with them on every
conclusion except the order effect on ingestion, discussed in the first list.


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
  about 14 s; the last 77 books of B took about 5 s. Round r2 ran B first, and with one worker the gap
  narrowed (B 7.9, A 7.7 books/s indexed): the order of the pair, for instance the disk cache of the
  mirror, has an effect. It does not explain all of it: in the same position B is still ahead (first:
  B 7.9 against A 6.8 and 7.0 books/s; second: B 10.6 and 10.8 against A 7.7). With two and three workers B ingested faster in every round
  whichever ran first, while its indexing stayed between 10.5 and 11.6 books/s, and A varied between
  7.5 and 13.1 books/s. **The comparison of ingestion and indexing rates is inconclusive.**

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
postings at the same time, while in A the search instances have their own copy. In every r1 run except A with one worker, indexing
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
| Search throughput and latency at rest | A | 1.5 to 8.4 times the throughput at 32 clients (medians), lower p95 at every level |
| Search latency while indexing | A | Median p95 of 2.8 to 5.3 ms against 12.3 to 68.1 ms |
| Freshness | B | Median p50 of 2 ms against 72 to 109 ms |
| Memory and network | A | B 1.3 to 1.8 times the peak memory of the workers (medians); B sent 3 to 16 times more data (r1) |
| CPU | A with two and three workers | Similar with one worker; B used 1.8 times more with two and three (r1) |
| Indexing rate | Inconclusive | Median B/A from 1.03 to 1.51; with B first (r2, one worker) the gap disappeared |
| Loss of two of the three nodes | A | Index complete in A; 10 of 20 books searchable in B (`faults.md`, scenario 9) |
| Search worker frozen for 30 s | A | No failed request in A; outage of 28.7 s in B (`faults.md`, 4.4.1) |

Design B would be the choice if an update had to be visible as soon as it is confirmed, or if the index
did not fit on every node.

The decision is supported by three repetitions on one computer. The network between computers, which
Design B crosses on its reads and Design A does not, was not part of the measurement, and neither was
the cost of the backups of B. Two experiments would resolve what is open:

- `run-pair.sh` with `2nodes` and `3nodes` on three computers, for physical scaling and the backups.
- A run of the batch without search load, to separate ingestion from the cost of the queries.
