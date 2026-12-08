# Deployment

Two ways of running the system:

- **One machine, plain JVMs** (as in Stage 2): `start-all`, `load-corpus` and `stop-all`; see the
  root [README](../../README.md).
- **Cluster, in Docker**: one worker per node started with `node-up`, following the topology of
  `documents/cluster.md` section 2. The images come from [`../builds`](../builds).

## Cluster in Docker

1. On every node: clone the repository, run `mvn clean verify` and
   `./devops/builds/build-images.sh`, so every node runs the same commit.
2. Write the IPv4 address of each node in [`cluster.env`](cluster.env) (identical on every node).
3. On each node, start its worker with the design to run:

   ```bash
   ./devops/deployment/node-up.sh a n1      # n1: worker n1-w1 and the primary broker
   ./devops/deployment/node-up.sh a n2      # n2: worker n2-w1 and the failover broker
   ./devops/deployment/node-up.sh a n3      # n3: worker n3-w1
   ```

   On Windows: `.\devops\deployment\node-up.ps1 a n1`. Use `b` instead of `a` for Design B.
4. Load the corpus through any crawler, for example
   `CRAWLER_URL=http://<n2 address>:7001 ./devops/deployment/load-corpus.sh`. A `503` (broker
   unavailable) is retried (`INGEST_RETRIES`, default 10, every `INGEST_RETRY_DELAY` = 3 s).
5. Stop a worker with `./devops/deployment/node-down.sh a n1`. Its data stays in Docker volumes for
   the next start; `REMOVE_DATA=1` (PowerShell: `-RemoveData`) deletes it.

| File | Purpose |
|---|---|
| [`design-a/compose.yaml`](design-a/compose.yaml) | Worker with `INDEX_BACKEND=sqlite`, and the broker on the nodes of `BROKER_NODES` |
| [`design-b/compose.yaml`](design-b/compose.yaml) | The same with `INDEX_BACKEND=hazelcast`, the `HAZELCAST_*` settings and port `5701` |
| [`cluster.env`](cluster.env) | Node addresses (`N1_HOST`, …) and `BROKER_NODES` |
| `node-up`, `node-down` (`.sh`, `.ps1`) | Start and stop one worker of one node |

How it works:

- Each container publishes its ports on the host, and `n1`, `n2`, `n3` resolve to the addresses of
  `cluster.env` inside the containers, so the cluster `BROKER_URL` of the contract
  (`failover:(tcp://n1:61616,tcp://n2:61616)?…`) is used unchanged. `ADVERTISE_HOST` is the node's
  own address.
- Each worker and design is a separate Compose project (`ts-a-n1-w1`, `ts-b-n1-w1`, …) with its own
  volumes, so switching design never reuses the other design's data.
- The roles of a worker are chosen with `WORKER_ROLES`, for example
  `WORKER_ROLES=search ./devops/deployment/node-up.sh a n3`.
- **Process scaling**: `./devops/deployment/node-up.sh a n1 2` starts worker `n1-w2` on the same node
  with the role ports shifted by 10 (7011, 7012, 7013) and Hazelcast on 5702; only worker 1 starts the
  broker.
- On a single computer leave `cluster.env` as it is (`host-gateway`) and run only `n1`.

Until P2 (datalake replication) is merged, an indexer can only read documents stored by the crawler
of its own worker: on several nodes, a `BookDownloaded` taken by another worker's indexer fails, is
redelivered and can end in `ActiveMQ.DLQ`.
Consul, Nginx and the `/ready` checks are added to these files by A3.
