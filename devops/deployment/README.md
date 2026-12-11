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
3. Check that the clocks agree: several things compare timestamps taken on different nodes, namely
   `POST /index/rebuild` (see "Conflicts" in `documents/cluster.md`), the freshness measurements and the
   join and leave times of `devops/evidence`. `timedatectl` must show `System clock synchronized: yes`
   on Linux, and `w32tm /query /status` a recent `Last Successful Sync Time` on Windows. If it does
   not, fix it with `sudo timedatectl set-ntp true` (Linux) or `w32tm /resync` as administrator
   (Windows).
4. On each node, start its worker with the design to run:

   ```bash
   ./devops/deployment/node-up.sh a n1      # n1: worker n1-w1, Consul server, primary broker, gateway
   ./devops/deployment/node-up.sh a n2      # n2: worker n2-w1, Consul server, failover broker
   ./devops/deployment/node-up.sh a n3      # n3: worker n3-w1, Consul server
   ```

   On Windows: `.\devops\deployment\node-up.ps1 a n1`. Use `b` instead of `a` for Design B.
5. Load the corpus through any crawler, for example
   `SEARCH_URL=http://<n1 address>/api CRAWLER_URL=http://<n2 address>:7001 ./devops/deployment/load-corpus.sh`.
   With `SEARCH_URL` the script counts the books through the gateway: each indexer holds only the part of the
   books it took from the queue, so waiting for its own count would never reach the total. A `503` (broker
   unavailable) is retried (`INGEST_RETRIES`, default 10, every `INGEST_RETRY_DELAY` = 3 s).
6. Search through the gateway on n1, which only forwards to ready search instances:
   `curl "http://<n1 address>/api/search?q=whale"`. The `X-Upstream-Addr` response header tells
   which instance answered. The Consul UI is on `http://<any node>:8500/ui`.
7. Stop a worker with `./devops/deployment/node-down.sh a n1`. Its data stays in Docker volumes for
   the next start; `REMOVE_DATA=1` (PowerShell: `-RemoveData`) deletes it.

| File | Purpose |
|---|---|
| [`design-a/compose.yaml`](design-a/compose.yaml) | Worker with `INDEX_BACKEND=sqlite`, and the infrastructure of the node in profiles: `consul`, `broker`, `gateway` |
| [`design-b/compose.yaml`](design-b/compose.yaml) | The same with `INDEX_BACKEND=hazelcast`, the `HAZELCAST_*` settings, port `5701` and a gateway for `design-b` instances |
| [`cluster.env`](cluster.env) | Node addresses (`N1_HOST`, …), `BROKER_NODES`, `CONSUL_SERVER_NODES` and `GATEWAY_NODE` |
| `node-up`, `node-down` (`.sh`, `.ps1`) | Start and stop one worker of one node |

How it works:

- Each container publishes its ports on the host, and `n1`, `n2`, `n3` resolve to the addresses of
  `cluster.env` inside the containers, so the cluster `BROKER_URL` of the contract
  (`failover:(tcp://n1:61616,tcp://n2:61616)?…`) is used unchanged. `ADVERTISE_HOST` is the node's
  own address.
- Worker 1 of each node also starts the node's **Consul agent**: a server on `CONSUL_SERVER_NODES`
  (`-bootstrap-expect` = number of servers, joining the other ones), a client elsewhere. Every role
  registers in that agent (`<role>-<WORKER_ID>`, tag `design-a`/`design-b`, check `GET /ready` every 2 s) and
  registers again on its own after a Consul restart; it keeps working while Consul is down.
- The **gateway** (Nginx + consul-template) runs on `GATEWAY_NODE`. Its upstream holds only the
  passing `search` instances of its design and is reloaded when that set changes; an instance that
  fails mid-request is skipped and the request goes to another one. Only `GET /api/search`,
  `/api/search/filters` and `/api/books/{book_id}` are public; without ready instances it answers
  `503`.
- Each worker and design is a separate Compose project (`ts-a-n1-w1`, `ts-b-n1-w1`, …) with its own
  volumes, so switching design never reuses the other design's data.
- The roles of a worker are chosen with `WORKER_ROLES`, for example
  `WORKER_ROLES=search ./devops/deployment/node-up.sh a n3`.
- **Process scaling**: `./devops/deployment/node-up.sh a n1 2` starts worker `n1-w2` on the same node
  with the role ports shifted by 10 (7011, 7012, 7013) and Hazelcast on 5702; only worker 1 starts the
  infrastructure.
- **Fewer nodes**: to run on some of the nodes of `cluster.env`, give the same `CLUSTER_NODES` to every
  `node-up`, for example `CLUSTER_NODES="n1 n2" ./devops/deployment/node-up.sh a n1`. Consul then
  waits only for those servers (with three expected and two started it never elects a leader), and
  `INDEX_PEERS` and `HAZELCAST_MEMBERS` hold only those nodes. Consul remembers its servers in its
  volume: stop the previous cluster with `REMOVE_DATA=1` before changing the number of nodes.
- On a single computer leave `cluster.env` as it is (`host-gateway`) and run only `n1`: Consul runs
  as a single server and instances advertise the IPv4 gateway of Docker's bridge network.

Measured on one computer (Docker Desktop, Design A): a search instance that becomes ready enters the
gateway in about 0.7 s, and a crashed one leaves it in about 1.6 s with no failed request, since the
gateway retries on the other instance. A6 measures these times on the lab cluster.

Every book is stored on `DATALAKE_REPLICAS` nodes (default 2; 1 on a single computer) before it is
announced, and an indexer on any node reads it from the crawler of a node that holds it
(`documents/cluster.md`, section 7.2), so any worker can take any `BookDownloaded`. A crawler only
replicates to the crawlers of other nodes that are ready in Consul: with fewer than
`DATALAKE_REPLICAS` nodes up, ingestion answers `503` and the crawl queue retries.

Design A: every search instance keeps a copy of the index and pulls the changes of every indexer and
search instance of `cluster.env`. `node-up` builds `INDEX_PEERS` from that file (the same list on every
node; set `WORKERS_PER_NODE` on every node when it runs more than one worker per node, or give
`INDEX_PEERS` explicitly), and `INDEX_MAX_LAG_SECONDS` (default 10) sets how long a copy may take to apply
a change it knows about. A copy is ready for the gateway only when it has caught up with the peers that
answer and none of the versions it has seen has waited longer than that; `GET /ready` says why it is not.
With `WORKERS_PER_NODE=2` the list also holds the second worker of every node, even on a node that has
none: those peers are skipped as unreachable, at the cost of one failed connection per pull round. The
settings are also passed to Design B through the shared Compose service, where they are ignored
(`INDEX_BACKEND=hazelcast`).

In Design B the indexers are the Hazelcast members and the search instances are their clients.
`node-up` builds `HAZELCAST_MEMBERS` from `cluster.env` (the member of every worker of every node, port
`5700` + worker number, so `WORKERS_PER_NODE` also counts here) unless you set it. A search instance
starts without waiting for the members: `GET /health` answers at once, and `GET /ready` says `Hazelcast
client is not connected to the cluster` until the client connects (`documents/cluster.md`, section 6.2).
It reconnects by itself after the cluster has been lost.
