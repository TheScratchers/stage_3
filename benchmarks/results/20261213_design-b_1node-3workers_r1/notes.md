# Notes

- **Single-computer run**, not the lab: node `n1` with three workers on one computer, see
  `../20261213_design-a_1node-3workers_r1/notes.md`.
- Baseline of the single-computer fault tests of design B. The three indexers form a Hazelcast cluster
  of three members (`Members {size:3` in `logs-n1.log`).
- 20 books through the three crawlers (`load.txt`), `integrity-before.txt` INTACT, `task-matrix.csv` with
  ingest, index and search on the three workers.
