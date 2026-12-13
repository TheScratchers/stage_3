# How this run was started

Growing-index run of both designs (pair: `20261213-1827_design-a_1node-growing_r1`, `20261213-1837_design-b_1node-growing_r1`), 2026-12-13, on one laptop
(HP 15-fc0xxx, AMD Ryzen 7 7730U, 8 cores / 16 threads, 16 GB of memory, Windows 11), **without Docker**.

The `node-up`, `node-down` and `monitor-up` commands in `command.txt` are the ones the script prints for a
Docker cluster; **they were not executed**. The services ran as plain JVMs (`-Xmx1g` each): one broker, one
crawler, one indexer and one search. There was no gateway, no Consul and no resource monitor.

Corpus mirror, kept running during the whole pair:

    java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir C:/dev/bench-mirror --port 8080

Both designs:

    NO_PROMPT=1 GATEWAY_URL=http://localhost:7003 MIRROR_URL=http://localhost:8080 \
    CRAWLERS=http://localhost:7001 INDEXERS=http://localhost:7002 SEARCHES=http://localhost:7003 \
    UP_CMD="bash up.sh" DOWN_CMD="bash down.sh" ./benchmarks/cluster/run-growing.sh 1node 1

`up.sh` starts every size with an empty `DATA_DIR`: it runs `devops/deployment/start-all.sh` with
`GUTENBERG_BASE_URL=http://localhost:8080 TASK_LOG_SEARCH=false DATALAKE_REPLICAS=1` and

- Design A: `INDEX_BACKEND=sqlite INDEX_PEERS=localhost:7002 INDEX_MAX_LAG_SECONDS=10`. With `INDEX_PEERS`
  the search instance pulls the changes into its own copy, as in the cluster, instead of reading the
  database of the indexer;
- Design B: `INDEX_BACKEND=hazelcast HAZELCAST_MEMBERS=127.0.0.1:5701 ADVERTISE_HOST=127.0.0.1` (one member).

`down.sh` runs `devops/deployment/stop-all.sh` and deletes `DATA_DIR`.

The `raw.csv` files of the search load are compressed (`raw.csv.gz`).
