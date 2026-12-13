## Comparative benchmark of the index designs

### Method

The question is which index design serves this search engine better on a small cluster: Design A,
where every search instance keeps a local SQLite copy that pulls the changes of the indexers, or
Design B, one distributed index in Hazelcast held by the indexers and read by the search instances
as clients. Both designs run the same images, the same crawlers, datalake and broker, the same
tokenizer and the same query set; only `INDEX_BACKEND` changes. Differences between them therefore
come from the index, which the ingestion rate, measured in both designs, is expected to confirm.

**Configurations.** A baseline and three scaling configurations, separating physical scaling (more
computers) from process scaling (more workers on the same computers):

| Config | Nodes | Workers per node | Role of the configuration |
|---|---|---|---|
| `1node` | 1 | 1 | Baseline. Design B has no other node to keep a backup on |
| `2nodes` | 2 | 1 | Physical scaling |
| `3nodes` | 3 | 1 | Physical scaling |
| `3nodes-2w` | 3 | 2 | Process scaling: more JVMs on the same hardware |

Every worker runs the three roles. The settings are the same in every run: `-Xmx1g` per worker,
two indexing consumer threads, `DATALAKE_REPLICAS=2` (1 in `1node`), `HAZELCAST_BACKUP_COUNT=1`, and
`TASK_LOG_SEARCH=false` in both designs, so that writing one log line per query does not weigh on
the search latency (section 10 of the cluster contract asks to state it).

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
| Freshness | For each of the 20 sample books, `POST /index/update/{id}` on one indexer, then `GET /books/{id}` on every search instance (found in Consul, not through the gateway) every 20 ms until it serves the new `indexed_at` | The last instance that serves it |
| Resources | The node monitor on every node, with the run id: CPU and memory of every process, including Consul, Nginx, the brokers and the monitor itself | — |

Freshness is timed entirely on the computer that runs the test, from the response of the update
(returned after the commit) to the first poll that sees it, so the clocks of the nodes do not need to
agree. Its resolution is the 20 ms poll interval.

Query equivalence is checked before speed is compared, on the same logical index state (the 300
books), as section 12 of the cluster contract requires: a faster design that answers differently
would not be comparable.

**Pairing and repetitions.** Each configuration is run three times. In each repetition A and B run
one after the other on the same machines, in alternating order (r1 A then B, r2 B then A, r3 A then
B), so that neither design always gets the warmer caches or the cooler computers. Each design starts
from empty nodes: `node-down` with `REMOVE_DATA=1`, then `node-up`. Every run has an id,
`<yyyyMMdd-HHmm>_design-<a|b>_<config>_r<n>`, and its directory in `benchmarks/results/` holds the
exact command and settings, the instances that took part, the host description and every raw file.

**What is reported.** For each configuration and design, the median of the three repetitions with
its range (minimum to maximum), and for each pair the ratio B/A of the same repetition, which
cancels what both designs of a pair share (the machines and their state that day).

### Limits of the method

- The load client runs on n1 by default, next to a worker, the gateway, a broker and the corpus
  mirror, and takes CPU from them. Both designs pay the same cost; running `run-pair.sh` from a
  separate computer (`CONSUL_URL` and `GATEWAY_URL` pointing to n1) removes it if one is available.
- Search under indexing uses a fixed 30 s window from the start of the batch. If indexing ends
  earlier, part of the window measures an index at rest; the run records a warning.
- `1node` is not a fair baseline for the fault tolerance of Design B (no backup is possible); it is
  a baseline for speed only. Recovery after a node loss is measured in the fault tests.
- Throughput is measured in books per second, the same unit in both designs. The size of each book
  varies 400 times, so rates of different corpora are not comparable; the corpus is fixed for that
  reason.
- Three repetitions show the spread between runs but are not enough for a statistical test; the
  report gives ranges, not confidence intervals.

### Results on a single computer (20261213)

We lost the lab session in which the benchmark was planned, so it ran on **one computer**
(`benchmarks/results/hosts/host-single-20261213.txt`: 24 logical CPUs, 32 GB RAM, Docker Desktop on Windows 11), with
the method above and three repetitions in alternating order. Only the configurations that fit on one computer were run:

| Config | Nodes | Workers | Role |
|---|---|---|---|
| `1node` | 1 | 1 | Baseline, the same as in the lab plan |
| `1node-2w` | 1 | 2 | **Process scaling** on the same computer |
| `1node-3w` | 1 | 3 | **Process scaling** on the same computer |

`2nodes`, `3nodes` and `3nodes-2w`, which scale across computers, were **not run**. These results say nothing
about adding machines: every worker, the gateway, the broker, Consul, the corpus mirror and the load client share
the same CPUs, and none of the traffic crosses a real network. Command: `./benchmarks/cluster/run-single-computer.sh <r>`.
The table comes from `java benchmarks/cluster/Summarize.java benchmarks/results '^20261213-'`
(`benchmarks/results/summary-single-computer-20261213.md`, with the run id of every cell). The raw files of the
load client (`raw.csv`) are compressed (`raw.csv.gz`).

**Query equivalence.** 7 of the 9 pairs are `EQUIVALENT`. In `1node-3w` r2 and r3, design A answered with 299
and 298 books instead of 300 (`equivalence.txt`, `total_books` of the filters). The capture ran just after the
indexers had committed the 300 books, and the search instance that answered had not yet pulled the last 1–2
updates from the other two indexers. This is design A's publication rule: a copy stays ready while it lags
less than `INDEX_MAX_LAG_SECONDS` (10 s). The copies did catch up: in the freshness test that followed, all three
instances served every update (`not_seen 0`). Design B answered the same in all 9 runs. The speed figures of these
two pairs are kept, because the load at rest started tens of seconds later, but the pair is not a strict
comparison on the same index state.

#### `1node` (baseline)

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

#### `1node-2w` (process scaling)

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

#### `1node-3w` (process scaling)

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

#### What the single-computer results show

- **Search: A serves more at every level.** At 32 clients, `1node` A serves 8.4× the queries of B (8 059 vs
  963 req/s), with p95 7.0 vs 40.6 ms. With one worker, B saturates at about 960 req/s; we did not establish
  why (one search process, one Hazelcast member). With 2–3 workers B rises to about 5 000 req/s, and A stays ahead
  (B/A ≈ 0.67×). A does not gain from more workers on the same computer (8 059 → 7 322 req/s): the gateway and
  the client share the CPUs with the workers. This is process scaling, not machine scaling.
- **Search while indexing: B suffers more.** With 8 clients during indexing, B's p95 is 4.6× (1 worker) to 13.5×
  (3 workers) that of A. B's queries compete with the writes of the shared index; A's local copies do not.
- **Indexing: B is faster with one worker** (10.6 vs 7.0 books/s, 1.5×). The gap shrinks with more workers
  (1.03× and 1.31×), and A varies a lot between repetitions (7.5–13.1 books/s).
- **Freshness: B is 30–50× faster.** In B an update is visible in 2 ms (p50) and at most 13 ms. In A each copy
  has to pull it: p50 72–109 ms, max up to 286 ms, growing with the number of copies.
- **Memory: B uses 1.2–1.8× more.** Every Hazelcast member holds partitions plus their backups in the JVM heap.
  A keeps an SQLite copy per worker, mostly on disk.
- No search errors in any of the 18 runs (6 load levels each).

Decision for the tested workload (search-heavy, one computer): **A gives more throughput and lower tail latency**,
both at rest and during indexing. B wins on freshness and indexing rate. Two things could change the decision:

- the lab configurations across computers, where A pays for a full copy per node and B for remote access;
- the fault tests (`faults.md` 5.4.1), where a frozen member stops all of B's search.

The experiment that would settle it is `2nodes`/`3nodes` in the lab with the same scripts.
