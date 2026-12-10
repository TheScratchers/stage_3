# Search Engine – Stage 3: Distributed Search Cluster

Big Data · BSc in Data Science and Engineering · Universidad de Las Palmas de Gran Canaria (ULPGC) — team **TheScratchers**

Stage 3 takes the Stage 2 services and deploys them as a cluster: several instances of each service
on different nodes, interchangeable workers, service discovery with readiness-based routing, and
two deployment designs compared under load and under node failures.

| Service | Responsibility | Default port |
|---|---|---|
| `crawler-service` | Downloads Project Gutenberg books, splits header/body and stores them in the datalake | 7001 |
| `indexer-service` | Extracts metadata (title, author, language, year) and builds the inverted index | 7002 |
| `search-engine-service` | Front-end API: keyword search with author, language and year filters and pagination | 7003 |
| `broker` | ActiveMQ broker carrying the `BookDownloaded` and `BookIndexed` events | 61616 |

The shared rules (data ownership, SQLite schema, events, tokenizer, corpus) are in
[`documents/contracts.md`](documents/contracts.md), the cluster rules (roles, settings, readiness,
discovery, tracing, run ids) in [`documents/cluster.md`](documents/cluster.md), and every HTTP
endpoint is specified in [`documents/openapi.yaml`](documents/openapi.yaml) (OpenAPI 3.0).

## Repository layout

```text
stage_3/
├── pom.xml                       # parent POM: modules, dependency versions, plugins, "jmh" profile
├── services/
│   ├── common/                   # shared model, tokenizer, configuration and SQLite helpers
│   ├── broker/                   # ActiveMQ broker process
│   ├── crawler-service/
│   ├── indexer-service/
│   └── search-engine-service/
├── devops/
│   ├── builds/                   # Dockerfile, worker entrypoint and image build scripts
│   ├── integration-test/         # data-driven HTTP checks of the APIs and end-to-end pipeline
│   ├── delivery/                 # versioned distributable artifacts
│   ├── deployment/               # start, load and stop the system: plain JVMs or one Docker worker per node
│   └── monitor/                  # node monitor: CPU, memory and network of every process and container
├── benchmarks/                   # load-client/ (HTTP load generator), integration/ (experiments)
├── samples/                      # fixed corpus: books.txt, words.txt and the 20 books split in books/
└── documents/                    # contracts.md, cluster.md and openapi.yaml
```

### Architecture of each service

Every service follows a hexagonal (ports and adapters) architecture with the same layout:

```text
services/<service>/src/main/java/com/thescratchers/searchengine/<service>/
├── <Service>App.java             # entry point and composition root: wires adapters to ports
├── architecture/
│   ├── model/                    # immutable data: records exchanged by the use cases
│   ├── domain/                   # business rules and domain exceptions, no I/O
│   ├── ports/                    # interfaces the use cases need (storage, sources, events)
│   └── operations/               # use cases; they depend only on model, domain and ports
└── infrastructure/adapters/      # implementations of the ports and the inbound adapters
    ├── web/                      # HTTP controllers (Javalin)
    ├── broker/                   # ActiveMQ publishers and consumers
    ├── datalake/ · datamart/     # file system and SQLite storage
    └── gutenberg/                # Project Gutenberg HTTP client (crawler only)
```

Dependencies always point inwards: `operations` never imports an adapter, so a storage or
messaging technology can be replaced (for example a distributed in-memory index) by writing a new
adapter for the same port and wiring it in the `*App` class. Ports report failures with
technology-neutral exceptions (`StorageException`, `EventPublicationException`).

## Requirements

- JDK 17 or newer (the code targets Java 17)
- Maven 3.9 or newer
- Docker with Compose v2, only for the cluster deployment

## Build and test

```bash
mvn clean verify
```

This compiles every module, runs all the tests and produces one executable jar per service:
`services/<service>/target/<service>.jar`. Benchmark classes live under `src/test/java` and are never
included in those jars.

## Run the services on one machine

After `mvn clean verify`, the scripts in `devops/deployment/` start the whole system, load the fixed
corpus and stop it again (PowerShell on Windows, bash on Linux and macOS):

```bash
./devops/deployment/start-all.sh        # .\devops\deployment\start-all.ps1   broker, Indexer, Search, Crawler; waits for /health
./devops/deployment/load-corpus.sh      # .\devops\deployment\load-corpus.ps1 POST /ingest/{id} for samples/books.txt, waits until indexed
curl "http://localhost:7003/search?q=monster&limit=3"
./devops/deployment/stop-all.sh         # .\devops\deployment\stop-all.ps1    stops every process; the data is kept
```

`start-all` starts the broker first, then the Indexer and Search replicas and finally the Crawler,
each with `JAVA_OPTS` (default `-Xmx1g`). Each process writes its log to `DATA_DIR/logs/<name>.log`
and its PID to `DATA_DIR/run/<name>.pid`. Replicas and threads are set with environment variables:

| Variable | Default | Meaning |
|---|---|---|
| `INDEXER_REPLICAS` | `1` | Indexer processes, on ports `INDEXER_PORT`, `+10`, `+20`, ... (7002, 7012, ...) |
| `SEARCH_REPLICAS` | `1` | Search processes, on ports `SEARCH_PORT`, `+10`, `+20`, ... (7003, 7013, ...) |
| `INDEXER_WORKERS` | `2` | Consumer threads of each Indexer process |
| `BROKER_PORT` | `61616` | Port of the broker; every service gets `BROKER_URL=tcp://localhost:<port>` |
| `JAVA_OPTS` | `-Xmx1g` | JVM options of every service |

For example, `SEARCH_REPLICAS=2 INDEXER_REPLICAS=2 ./devops/deployment/start-all.sh`
(PowerShell: `$env:SEARCH_REPLICAS=2; $env:INDEXER_REPLICAS=2; .\devops\deployment\start-all.ps1`).

## Run the cluster in Docker

After `mvn clean verify`, build the images and start one worker per node (Design `a` or `b`):

```bash
./devops/builds/build-images.sh          # .\devops\builds\build-images.ps1
./devops/deployment/node-up.sh a n1      # .\devops\deployment\node-up.ps1 a n1   worker n1-w1, Consul, broker and gateway
./devops/deployment/load-corpus.sh       # 503 (broker unavailable) is retried
curl "http://localhost/api/search?q=monster&limit=3"   # through the gateway, to a ready search instance
./devops/deployment/node-down.sh a n1    # REMOVE_DATA=1 also deletes the worker's volumes
```

Node addresses go in `devops/deployment/cluster.env`; with its defaults only `n1` runs, on this
computer. Roles, process scaling and the multi-node steps are described in
[`devops/deployment/README.md`](devops/deployment/README.md).
The lab session (three computers, fault tests, integrity checks and what to record for the video)
is described step by step in [`devops/chaos/RUNBOOK.md`](devops/chaos/RUNBOOK.md).

Search API examples (full contract in [`documents/openapi.yaml`](documents/openapi.yaml)):

```bash
curl "http://localhost:7003/search?q=monster&limit=3"
curl "http://localhost:7003/search?q=adventure&author=twain&language=en&year=2004"
curl "http://localhost:7003/books/1342"
curl "http://localhost:7003/search/filters"
```

The Search Service starts even if the index or the broker are not available yet: searches answer
`503 UNAVAILABLE` until the Indexer has created the index, and the subscription to `BookIndexed`
events connects (and reconnects) in the background. CORS is enabled for any origin.

## Configuration

Every value is read from an environment variable, then from a JVM system property with the same
name (`-DKEY=value`), then from the default. Nothing is hard-coded in the services.

| Variable | Default | Meaning |
|---|---|---|
| `DATA_DIR` | `./data` | Root of `datalake/` and `datamarts/` (created on startup if missing) |
| `CRAWLER_PORT` | `7001` | HTTP port of the Crawler Service |
| `INDEXER_PORT` | `7002` | HTTP port of the Indexer Service |
| `SEARCH_PORT` | `7003` | HTTP port of the Search Engine Service |
| `INDEXER_WORKERS` | `2` | Consumer threads of each Indexer process |
| `BROKER_URL` | `tcp://localhost:61616` | ActiveMQ broker connector URL |
| `GUTENBERG_BASE_URL` | `https://www.gutenberg.org` | Source of the downloads (`/cache/epub/{id}/pg{id}.txt`) |
| `GUTENBERG_TIMEOUT_SECONDS` | `30` | Deadline of each download, including the complete body |
| `DATALAKE_LAYOUT` | `time_based` | Datalake structure: `time_based` (`yyyyMMdd/HH`, UTC), `book_based` or `batch_based` |

## API checks

[`devops/integration-test/`](devops/integration-test/README.md) holds automated HTTP checks of the
APIs with their expected results. The Search checks over a fixture run on every `mvn clean verify`.
The end-to-end checks start the whole system from its jars, load the fixed corpus and check the
front-end and internal APIs, including the exact `book_id`s returned for every query word:

```bash
java -jar devops/integration-test/target/integration-test.jar pipeline
java -jar devops/integration-test/target/integration-test.jar check http://localhost:7003 devops/integration-test/cases/search.json
```

## Fixed corpus

All tests, API checks and benchmarks use the same 20 Gutenberg books (`samples/books.txt`) and the
same 10 query words (`samples/words.txt`). The books are bundled in `samples/books/` already split
into `<id>.header.txt` and `<id>.body.txt`, so tests run offline.

## Benchmarks

- Crawler throughput and latency: `./benchmarks/run-ingestion-benchmark.sh`
  (`.\benchmarks\run-ingestion-benchmark.ps1`).
- JMH microbenchmarks live in `src/test/java/.../benchmark/` of each service:
  `mvn -pl services/indexer-service -Pjmh test-compile exec:exec -Djmh.args="-rf csv -rff jmh-results.csv"`.
- `benchmarks/load-client` sends concurrent searches to one or more Search replicas and records the
  latency percentiles per concurrency level together with the CPU and heap used by the load client
  itself (`client-resources.csv`), so a throughput ceiling can be attributed to the services or to
  the load generator. `benchmarks/integration` runs every integration experiment with one command.
- Resource use of each cluster node (CPU and memory per process, network per container, node
  totals): `./devops/monitor/monitor-up.sh n1 <run id>` on every node and `monitor-down.sh n1` at the
  end; see [`devops/monitor/README.md`](devops/monitor/README.md).

See [`benchmarks/README.md`](benchmarks/README.md) for the experiments and the result files.

## Changes since Stage 2

The three defects reported in the Stage 2 review are fixed, each with a regression test:

- **Rebuild clean-up.** A rebuild removes a book only if it is still unavailable and was last
  indexed before the rebuild started, checked atomically in SQLite, so it never removes a newer
  update completed while it was running.
- **Concurrent failed ingest.** A failed attempt is recorded only if the book is not already
  available (one conditional upsert), so it can no longer erase a successful concurrent attempt.
- **Gutenberg deadline on Java 17.** The download deadline now covers the whole exchange, including
  a body that stalls after the headers.

The code was reorganised into the hexagonal layout above, the modules were renamed after the
services they build (`ingestion-service` → `crawler-service`, `indexing-service` →
`indexer-service`, `search-service` → `search-engine-service`, `api-tests` →
`devops/integration-test`), and so were their settings (`CRAWLER_PORT`, `INDEXER_PORT`,
`INDEXER_WORKERS`, `INDEXER_REPLICAS`).

## Technology versions

Java 17 · Javalin 6.1.3 · Gson 2.11.0 · SLF4J 2.0.9 · sqlite-jdbc 3.47.1.0 · ActiveMQ 6.3.2 ·
JMH 1.37 · JUnit 5.11.4 (all pinned in the parent `pom.xml`).
