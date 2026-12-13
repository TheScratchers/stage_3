# Notes

- **Single-computer run**, not the lab. One computer (`hosts/host-single-20261213.txt`) runs node `n1` with
  three workers (`CLUSTER_NODES=n1 WORKERS_PER_NODE=3`), the gateway, one broker and one Consul server.
  `DATALAKE_REPLICAS=1`: a second worker on the same computer does not count as a replica.
- Baseline of the single-computer fault tests of design A (scenarios 2, 3/4 and 8 of `documents/report/faults.md`).
- The 20 books of `samples/books.txt` were loaded through the three crawlers (7, 7 and 6 books; `load.txt`);
  `integrity-before.txt` is INTACT and `task-matrix.csv` shows ingest, index and search on the three workers.
