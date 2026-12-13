## 6. Growing index: the same batch on larger indexes

### 6.1 Question

The comparative benchmark changes the number of workers and of clients on a fixed corpus. This
experiment fixes both and changes the size of the index: how does the cost of adding the same batch
of books, and of answering the same queries, change as the index grows, in Design A (local SQLite
copies) and in Design B (distributed Hazelcast index)?

Both designs have a reason to slow down. A query reads the postings of every book that contains the
term and ranks them before returning the first 20, so common terms cost more with more books. When a
book is added, Design A updates larger tables on disk, and Design B rewrites the `postings` entry of
each of its terms, which grows with the number of books that contain the term (section 9.2 of the
cluster contract). The experiment measures how much each effect weighs at this scale.

### 6.2 Method

The experiment was designed for the three lab computers (`3nodes`), but the lab sessions planned for it
could not be held. It was run on **one laptop** (AMD Ryzen 7 7730U, 16 logical CPUs, 16 GB of memory,
Windows 11) **without Docker**: one crawler, one indexer and one search instance as plain JVMs
(`-Xmx1g` each), with the load client calling the search instance directly, without the gateway. In
Design A the search instance pulls the changes of the indexer into its own copy, as in the cluster.
Design B has a single Hazelcast member, so it keeps no backups. The corpus, the mirror and the query set
are those of the comparative benchmark; the computer and the way the services run are not, so **the
figures of this section cannot be compared with those of section 5**. The exact commands are in
`notes.md` of each run.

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
from an empty system. The alternative, growing one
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
| Cost of the queries | Load client with the 10 terms of `samples/words.txt`, 1 and 8 clients, 10 s warm-up and 30 s measured per level: throughput, mean, p95 and maximum latency, errors | Fixed window |

The designs are compared on the visibility time. In Design B a book can be searched when the indexer
commits it, so both times are almost equal; in Design A the copies still have to pull it, and the
difference between the two times is the cost of that publication.

Before the batch and before the queries, the script waits until every search instance reports the
expected number of books, so in Design A neither overlaps the copies still pulling earlier changes.
The query terms were chosen for the 20 books of the batch, so they always match, and match more books
as the base grows.

**Pairing and repetitions.** Both designs ran one after the other on the same computer, A first. **One
repetition was run**, so there is no spread between runs and the tables report single measurements: we
read the trend over the four sizes, not small differences. The directory of each run in
`benchmarks/results/` holds the command, the book lists, the raw files and `growing.csv`, with one row
per size.

### 6.3 Results

Run ids: `20261213-1827_design-a_1node-growing_r1` and `20261213-1837_design-b_1node-growing_r1`. No search request failed, and
the answers of A and B were identical at the four sizes (`equivalence.txt`: `EQUIVALENT`).

**Cost of adding the same 20 books**, in seconds from the first request:

| Base (books) | A: ingested | A: indexed | A: visible | B: ingested | B: indexed | B: visible |
|---|---|---|---|---|---|---|
| 20 | 0.9 | 3.1 | 3.3 | 1.5 | 1.7 | 1.7 |
| 100 | 0.8 | 6.2 | 6.8 | 1.9 | 4.0 | 4.1 |
| 200 | 0.8 | 7.3 | 8.5 | 1.3 | 1.8 | 1.8 |
| 280 | 0.9 | 11.4 | 18.9 | 1.6 | 2.1 | 2.1 |

- In Design A the same batch became more expensive at every size: from 3.3 to 18.9 s until it could be
  searched, 5.7 times more on a base 14 times larger. Its ingestion stayed under 1 s, so the increase is
  in writing the index.
- The publication to the copy also grew: the time between the commit of the indexer and the search
  instance serving the whole batch went from 0.2 to 7.5 s.
- In Design B the batch took about 2 s at three of the four sizes, with no growth that one run can
  show. The 4.0 s on the base of 100 do not follow the trend: two books took about 1.7 s each to index
  at the same moment. We did not find the cause.
- Building the bases shows the same: 280 books were indexed in 86.1 s in A and in 16.5 s in B.

**Cost of the same queries**, with the index at rest, 30 s per level:

| Books | Clients | A: queries/s | A: mean (ms) | A: p95 (ms) | B: queries/s | B: mean (ms) | B: p95 (ms) |
|---|---|---|---|---|---|---|---|
| 40 | 1 | 128 | 7.8 | 9.7 | 1584 | 0.6 | 0.7 |
| 120 | 1 | 116 | 8.6 | 10.8 | 1173 | 0.9 | 1.3 |
| 220 | 1 | 112 | 8.9 | 11.2 | 911 | 1.1 | 2.3 |
| 300 | 1 | 99 | 10.1 | 12.5 | 531 | 1.9 | 4.1 |
| 40 | 8 | 1058 | 7.6 | 22.0 | 6503 | 1.2 | 1.6 |
| 120 | 8 | 1234 | 6.5 | 10.6 | 2534 | 3.2 | 11.8 |
| 220 | 8 | 758 | 10.5 | 15.3 | 1984 | 4.0 | 6.0 |
| 300 | 8 | 638 | 12.5 | 17.5 | 1414 | 5.6 | 9.4 |

- Queries cost more in both designs as the index grew, and relatively more in B. With one client, the mean
  latency grew 1.3 times in A and 3.0 times in B; with 8 clients, 1.7 and 4.6 times. In B a query fetches
  the record of every book that contains the term, and there are more of them in a larger index.
- With one client A started from a much higher latency, 7.8 ms on an index of only 40 books, and added
  2.2 ms up to 300 books; B added 1.3 ms.

**B answered faster than A here, the opposite of section 5.** At 8 clients and 300 books, A answered 638
and B 1414 queries/s on this laptop, against 4741 and 921 (medians, `1node`) in the comparative
benchmark. The computer, the operating system under the services and the gateway are all different, so
the two results cannot be reconciled with these data. A possible cause is that A opens its SQLite file
for every query, which may cost much more on Windows than in the Linux containers of section 5; **we did
not test it**. The cluster is deployed in containers, so section 5 is the reference for which design
answers faster, and this section only for how each one changes with the size of the index.

**What it adds to the decision.** Adding books to a growing index is a weakness of Design A that the
fixed corpus of section 5 does not show. It matters little with many more queries than updates, the
workload for which we choose A, and it would favour B if books were added continuously. Repeating
`run-growing.sh` in containers, with three repetitions, would confirm whether the trend is the same there.

### 6.4 Limits of the method

- Indexing and visibility are polled every 200 ms, so differences of that order between two sizes or
  two designs are not significant.
- One repetition, always A first, on a laptop that also runs the load client and the mirror. The CPU and
  memory of the services were not recorded, because the node monitor runs in Docker.
- With one indexer, the search copy of A pulls from a single peer. The cost of merging the changes of
  several indexers, and that of the network and the backups in B, are not part of these figures.
- Both times include the ingestion the indexers wait for. The ingestion time is recorded
  separately to show whether it changes between sizes.
- A larger base also leaves the JVMs warmer when the batch arrives, which can hide part of the cost
  of a larger index. Starting at 20 books reduces this effect but does not remove it.
- 300 books are a small index, which fits in memory in both designs. The results show a trend up to
  that size and should not be extrapolated to a much larger one.
