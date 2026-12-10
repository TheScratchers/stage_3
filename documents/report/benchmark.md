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
