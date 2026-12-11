# Integration benchmarks

Tools and raw results of the benchmarks that exercise the running services over HTTP. The
microbenchmarks of individual components use JMH and live in `src/test/java/.../benchmark/` of
each service; see the root README.

## Load client

[`load-client/`](load-client) is a closed-loop HTTP load generator for the Search API. Each client
is a thread with its own HTTP/1.1 connection that sends a request, waits for the whole response and
sends the next one, with no think time. Client `c` starts at query `c` of the list and at replica
`c`, then moves through both lists in order, so the workload is deterministic and every replica
receives the same share of requests. Each concurrency level runs a warm-up that is not recorded,
followed by the measurement.

```bash
mvn clean verify
java -jar benchmarks/load-client/target/load-client.jar \
  --targets http://localhost:7003,http://localhost:7013 \
  --clients 1,2,4,8,16,32,64 --warmup 10 --duration 30 \
  --out benchmarks/results/20261101_search-latency-2-replicas
```

| Option | Default | Meaning |
|---|---|---|
| `--targets` | `http://localhost:7003` | Search replicas, comma-separated; requests are spread round-robin |
| `--clients` | `1,2,4,8,16,32,64` | Concurrency levels, run one after another |
| `--warmup` | `10` | Seconds of warm-up per level, not recorded |
| `--duration` | `30` | Seconds of measurement per level |
| `--path` | `/search?q={q}` | Request path; `{q}` is replaced by the URL-encoded query word (e.g. `/search?q={q}&language=en`) |
| `--queries` | `samples/words.txt` | One query word per line; the fixed workload of the corpus by default |
| `--out` | `benchmarks/results/<UTC time>_search-load` | Results directory |

## Results directory

Every run writes one directory, so that each table of the report can link the raw data and the
exact command that produced it:

| File | Content |
|---|---|
| `raw.csv` | One row per measured request: `clients, client, target, query, status, start_us, latency_us, total` |
| `summary.csv` | One row per level: `clients, requests, errors, throughput_rps, mean_ms, p50_ms, p95_ms, p99_ms, max_ms` |
| `command.txt` | Exact command line, start time and resolved settings |
| `host.txt` | OS, CPU model, logical processors, memory and JVM of the machine that ran the client |

- `status` is `-1` when no response was received. Latency percentiles use the nearest-rank method
  over successful requests only; failed requests are counted in `errors`.
- `total` is the number of matches returned by each request. All rows of the same query must have
  the same `total`, which checks that every replica returns the same answer, not only how fast it
  answers.

Official runs are made on the team's reference machine and committed as
`benchmarks/results/<yyyyMMdd>_<experiment>/`. How the services were started for each experiment
(number of replicas, JVM heap, broker settings) is stated next to its table in the report.

## Integration benchmarks of the whole system

[`integration/`](integration) runs every integration experiment of the report with one command. It
starts the real system for each run (broker, Ingestion, Indexing and Search from their jars, each in
its own JVM with a fixed `-Xmx`), loads the fixed corpus, measures, stops everything and writes one
results directory per experiment. The books are served from `samples/books` by a local stand-in for
Project Gutenberg, so network latency is never part of a measurement.

| Directory | What it measures | Files |
|---|---|---|
| `<day>_search-latency-1-replica` | Latency (p50/p95/p99) and throughput of `GET /search` with 1, 2, 4, 8, 16, 32 and 64 concurrent clients, one Search replica | `raw.csv`, `summary.csv` (see the load client above) |
| `<day>_search-latency-2-replicas` | The same with two Search replicas behind round-robin clients | idem |
| `<day>_indexing-throughput` | Books indexed per second from the queue with 1, 2 and 4 consumer threads and with two Indexing replicas; 200 `BookDownloaded` events per run, 3 runs each; `index_ok` checks that re-indexing never duplicated a book | `raw.csv` |
| `<day>_coordination` | Per book: `POST /ingest` response, `BookIndexed` arrival and visibility in Search; and the same re-indexing through the broker versus a direct `POST /index/update` | `chain.csv`, `direct-vs-event.csv`, `summary.csv` |

Every directory also has `command.txt` (exact command, commit, topology, JVM heap, SQLite and broker
settings, method), `host.txt`, `resources*.csv` (CPU % and resident memory of each process, sampled
every second or half second; 100 % is one busy core) with `resources-summary.csv`, and `disk.csv`
(bytes of the datalake, the ingestion log, the datamart and the broker store for the corpus).

### Official run on the reference machine

The complete run takes about 20 minutes. All three runs of the report (P6, M6 and this one) use the
same machine, JDK and commit.

1. Check the environment: `java -version` and `mvn -v` must show Temurin 21.0.12 and Maven 3.9.16.
2. Use a clean clone outside OneDrive, on the agreed commit of `main`:
   `git clone https://github.com/TheScratchers/stage_2.git C:\bench\stage_2`, then `cd C:\bench\stage_2`.
3. Plug the computer in, select the maximum performance power plan, and close every other program
   (browser, games, chat, OneDrive, Steam). Pause Windows updates.
4. Build: `mvn clean verify` must end with `BUILD SUCCESS`.
5. Trial run (about 2 minutes, results in a throw-away folder):
   `java -jar benchmarks/integration/target/integration-bench.jar --quick --out trial-results`
6. Official run, from the repository root, without touching the computer while it runs:
   `java -jar benchmarks/integration/target/integration-bench.jar`
7. Delete `trial-results`. Commit the four new `benchmarks/results/<day>_*` directories on a branch
   `bench/integration` and open a pull request.

Options: `--quick` (levels 1, 4, 16 and short runs), `--only latency,indexing,coordination`,
`--heap 1g` (`-Xmx` of every service) and `--out DIR` (default `benchmarks/results`).

## Cluster benchmark: paired design A/B runs (Stage 3)

[`cluster/`](cluster) measures the cluster of Stage 3 with the same load on Design A (local SQLite
copies) and Design B (Hazelcast), following section 12 of `documents/cluster.md`. Search load is
generated with the load client above; resource use comes from the node monitor (`devops/monitor/`).
Short step-by-step guide for the lab session, in Spanish: [`cluster/LAB.md`](cluster/LAB.md).

### Throughput corpus and local mirror

The 20 books of `samples/books.txt` index in a few seconds, too little to measure a rate. The
benchmark uses [`samples/bench-books.txt`](../samples/bench-books.txt): 300 fixed books (the 20 samples
first, then the first English texts of the Gutenberg catalog that the crawler accepts; the rule and
the sizes are in its header). The books are not in the repository: `mirror fetch` downloads them
once and checks them against [`samples/bench-books.sha256`](../samples/bench-books.sha256), and
`mirror serve` serves them on n1, so the network to gutenberg.org is never part of a measurement and
every run reads exactly the same text.

```bash
java -jar benchmarks/cluster/target/cluster-bench.jar mirror fetch --books samples/bench-books.txt --dir ~/bench-mirror
java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir ~/bench-mirror --port 8080   # keep it running
```

The workers download from it with `GUTENBERG_BASE_URL=http://n1:8080` (printed by `run-pair.sh`).

### Measurements

| Command of `cluster-bench.jar` | What it measures | Files |
|---|---|---|
| `ingest-index` | Queues the corpus with `POST /crawl/{id}` spread over the crawlers and polls until every book is in the ingestion log (ingestion) and counted by the indexers (indexing): books/s for both, from the first request. With `--searches`, also the time until every search instance serves the whole batch (`visible_s`) | `ingest-index-progress.csv`, `ingest-index-summary.csv` |
| `equivalence capture` / `compare` | Answers of the query set (`devops/integration-test/cases/corpus-search.json`) through the gateway; two captures are equivalent when every answer is identical except the `indexed_at` and `index_updated_at` timestamps | `equivalence-<design>.tsv`, `equivalence.txt` |
| `freshness` | For each book, `POST /index/update/{id}` on one indexer, then `GET /books/{id}` on every search instance every 20 ms until it serves the new `indexed_at`; all times are taken on the computer that runs it, so node clocks do not matter | `freshness.csv`, `freshness-summary.csv` |
| `discover` | Ready instances of one role and design, from Consul | — |

`ingest-index --count` is `sum` in Design A (each indexer counts only the books it indexed) and `max`
in Design B (every indexer sees the whole index). It refuses to start if a book of the corpus is
already ingested: every design starts from empty nodes.

### One paired run

`run-pair.sh <config> <repetition>` runs both designs of one configuration, from the computer that
drives the load (n1, or a separate computer with `CONSUL_URL` and `GATEWAY_URL` pointing to n1):

| Config | Nodes | Workers per node | Scaling |
|---|---|---|---|
| `1node` | n1 | 1 | baseline (`DATALAKE_REPLICAS=1`; Design B has no node to keep a backup on) |
| `2nodes` | n1, n2 | 1 | physical |
| `3nodes` | n1, n2, n3 | 1 | physical |
| `3nodes-2w` | n1, n2, n3 | 2 | process (ports +10, Hazelcast +1) |

`cluster.env` keeps the addresses of the three nodes in every configuration: the printed commands set
`CLUSTER_NODES` to the nodes that take part (`devops/deployment/README.md`).

Odd repetitions run A then B, even ones B then A. For each design the script prints the `node-up`
and `monitor-up` commands of every node with the run id and waits; then it measures, in this order,
into `benchmarks/results/<yyyyMMdd-HHmm>_design-<a|b>_<config>_r<n>/`:

1. `ingest-index/` with `load-indexing/` (8 search clients through the gateway for 30 s at the same
   time: search latency while the index changes);
2. `equivalence-<design>.tsv` on the indexed corpus;
3. `load-rest/`: the load client through the gateway at 1, 2, 4, 8, 16 and 32 clients, 10 s warm-up and
   30 s per level;
4. `freshness/` with the 20 sample books.

Then it prints the `monitor-down` and `node-down` commands (`REMOVE_DATA=1`). After both designs it
compares the two captures (`equivalence.txt`) and writes `pair.txt` with both run ids in each
directory. Every directory also has `command.txt` (command, settings and the instances found) and
`host.txt` (the computer that drove the load); copy each node's `resources-<node>.csv` and
`resources-summary-<node>.csv` into it.

```bash
./benchmarks/cluster/run-pair.sh 3nodes 1                  # r1: A then B
./benchmarks/cluster/run-pair.sh 1node 1 --only a --quick  # rehearsal: 20 books, short levels
```

Settings are environment variables listed at the top of the script (`BOOKS`, `SEARCH_CLIENTS`,
`INDEXING_LOAD_S`, ...). `--quick` uses the 20 sample books, levels 1 and 4 and 5 s runs. Without
Docker, a rehearsal on one computer runs against `devops/deployment/start-all.sh` (started with
`GUTENBERG_BASE_URL` pointing to the mirror and one indexer, `INDEXER_REPLICAS=1`) with
`NO_PROMPT=1 GATEWAY_URL=http://localhost:7003 CRAWLERS=... INDEXERS=... SEARCHES=...` instead of
Consul; its numbers are not results of the report.

## Growing index: the same batch and queries on larger indexes

`run-growing.sh <config> <repetition>` answers how the cost of one more batch, and of the same
queries, changes as the index grows. It uses the corpus, mirror, configurations, design order and
settings of `run-pair.sh` (both load their shared functions from `cluster/bench-lib.sh`).

The batch is always the same 20 books (`samples/books.txt`), added on top of a base of 20, 100, 200
and 280 other books of `samples/bench-books.txt`. A book cannot be ingested twice, so every size
starts from empty nodes: the script prints the `node-down` and `node-up` commands between sizes. The
monitor is started once per design and runs across all of them.

```bash
./benchmarks/cluster/run-growing.sh 3nodes 1                  # r1: A then B
./benchmarks/cluster/run-growing.sh 1node 1 --only a --quick  # rehearsal: 5 books on bases of 5, 10 and 15
```

Each design writes `benchmarks/results/<yyyyMMdd-HHmm>_design-<a|b>_<config>-growing_r<n>/`:

| File | Content |
|---|---|
| `growing.csv` | One row per base size: time of the base and of the batch (ingestion, indexing, books/s), time until every search instance serves the batch (`batch_visible_s`) and, per concurrency level `c<n>`, errors, throughput, mean, p95 and maximum latency |
| `size-<N>/base/`, `size-<N>/batch/` | Raw files of `ingest-index`; `base.txt` and `batch.txt` are the exact book lists |
| `size-<N>/load/` | Raw files of the load client (1 and 8 clients, 10 s warm-up, 30 s measured) |
| `size-<N>/equivalence-<design>.tsv`, `equivalence.txt` | Answers of the query set, compared between the designs at every size |
| `command.txt`, `host.txt`, `pair.txt` | As in a paired run |

Compare the designs on `batch_visible_s`: `batch_index_s` ends when the indexers commit, and in Design A
the search copies still have to pull the batch. Both are polled every 200 ms. Each step waits until every
search instance serves its books, so the batch and the queries never overlap copies still pulling.

The smallest base is 20 books and not 0 because on an empty index the batch is indexed by JVMs that
have just started: in rehearsals of Design B it took longer there than on a base of 20. `SIZES=0,...`
still works, read as a cold start.

For a rehearsal without Docker, `UP_CMD` and `DOWN_CMD` replace the prompts with commands that start
and empty a local system (`start-all.sh`, `stop-all.sh` and deleting `DATA_DIR`; the design is in
`$DESIGN`).
