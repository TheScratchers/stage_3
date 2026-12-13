## 6. Growing index: the same batch on larger indexes

### 6.1 Question

The comparative benchmark changes the number of computers and of clients on a fixed corpus. This
experiment fixes both and changes the size of the index: how does the cost of adding the same batch
of books, and of answering the same queries, change as the index grows, in Design A (local SQLite
copies) and in Design B (distributed Hazelcast index)?

Both designs have a reason to slow down. A query reads the postings of every book that contains the
term and ranks them before returning the first 20, so common terms cost more with more books. When a
book is added, Design A updates larger tables on disk, and Design B rewrites the `postings` entry of
each of its terms, which grows with the number of books that contain the term (section 9.2 of the
cluster contract). The experiment measures how much each effect weighs at this scale.

### 6.2 Method

Images, corpus, mirror, worker settings and gateway are those of the comparative benchmark. The
configuration is `3nodes`: three computers with one worker each.

**Batch and bases.** The batch is always the same 20 books (`samples/books.txt`, 11.7 MB of raw
text). It is added on top of a base of other books, taken in a fixed order from
`samples/bench-books.txt`, so each base contains the previous one:

| Base (books) | Base (MB of raw text) | Books after the batch | MB after the batch |
|---|---|---|---|
| 20 | 12.2 | 40 | 23.9 |
| 100 | 61.5 | 120 | 73.2 |
| 200 | 123.0 | 220 | 134.7 |
| 280 | 149.6 | 300 | 161.2 |

A book cannot be ingested twice, so using the same batch at every size requires starting each size
from empty nodes (`node-down` with `REMOVE_DATA=1`, then `node-up`). The alternative, growing one
index with a different batch each time, is faster to run but would compare batches of very different
size, because the books go from 20 KB to 8.3 MB. The smallest base is 20 books and not 0 because on
an empty index the batch is indexed by JVMs that have just started, and its time would measure the
cold start.

**Measurements.** `benchmarks/cluster/run-growing.sh` takes them in this order for every size:

| Measurement | How | Completion point |
|---|---|---|
| Base | The base is ingested and indexed, and its time recorded | Every search instance reports the books of the base |
| Cost of the batch | The 20 books queued with `POST /crawl/{id}`: ingestion time, indexing time and visibility time, from the first request | Indexing: the indexers have committed the 20 books. Visibility: every search instance serves them |
| Query equivalence | The answers to the query set of the integration tests, captured in each design and compared at the end of the pair | All answers identical, except the `indexed_at` and `index_updated_at` timestamps |
| Cost of the queries | Load client through the gateway with the 10 terms of `samples/words.txt`, 1 and 8 clients, 10 s warm-up and 30 s measured per level: throughput, mean, p95 and maximum latency, errors | Fixed window |
| Resources | The node monitor on every node, running across all the sizes of a design | — |

The designs are compared on the visibility time. In Design B a book can be searched when the indexer
commits it, so both times are almost equal; in Design A the copies still have to pull it, and the
difference between the two times is the cost of that publication.

Before the batch and before the queries, the script waits until every search instance reports the
expected number of books, so in Design A neither overlaps the copies still pulling earlier changes.
The query terms were chosen for the 20 books of the batch, so they always match, and match more books
as the base grows.

**Pairing and repetitions.** Both designs run one after the other on the same machines (r1: A
then B). The run has an id, `<yyyyMMdd-HHmm>_design-<a|b>_3nodes-growing_r<n>`, and its directory in
`benchmarks/results/` holds the command, the book lists, the raw files and `growing.csv`, with one row
per size. Each size needs its own empty cluster, so one repetition takes eight restarts of the three
computers. The plan was one repetition in the lab; with a single repetition the tables would report
that run, and a difference between sizes or designs smaller than the run-to-run variation of the
comparative benchmark would not be treated as significant.

### 6.3 Results

**This experiment was not run.** It needs the three lab computers (`3nodes`) and eight restarts of
them per repetition, and the lab sessions planned for it could not be held before the delivery. A run on
one computer (`1node-3w`) was prepared but not started: `run-growing.sh` had never been tried with
`LOCAL_NODES=1`, and there was no time left to rehearse it and run it. No result is reported, and the
report draws no conclusion about how either design behaves as the index grows.

The method above, `benchmarks/cluster/run-growing.sh` and the query set are kept so that the
experiment can be run as described. What the other sections show is related but not a substitute:
the comparative benchmark (section 5) measures both designs on a fixed index of 300 books, and its
freshness test measures how long one update takes to become visible in each design.

### 6.4 Limits of the method

- Indexing and visibility are polled every 200 ms, so differences of that order between two sizes or
  two designs are not significant.
- In Design A each indexer stores only the books it indexed, about a third of the corpus with three
  indexers, while the search copies hold all of it. The indexing time of A therefore reflects
  databases smaller than the complete index; only the visibility time includes writing to a complete
  one.
- Both times include the ingestion the indexers wait for. The ingestion time is recorded
  separately to show whether it changes between sizes.
- A larger base also leaves the JVMs warmer when the batch arrives, which can hide part of the cost
  of a larger index. Starting at 20 books reduces this effect but does not remove it.
- 300 books are a small index, which fits in memory in both designs. The results would show a trend up to
  that size and should not be extrapolated to a much larger one.
- The load client runs on n1, next to a worker, as in the comparative benchmark.
