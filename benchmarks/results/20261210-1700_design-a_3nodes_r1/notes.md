# 20261210-1700_design-a_3nodes_r1

Fault test, scenario 1 of `devops/chaos/RUNBOOK.md`: loss of one whole node while search is under a
probe. Design A, three physical computers in the lab, one worker per node with every role
(`crawler,indexer,search`), `DATALAKE_REPLICAS=2`.

| Node | Address | Also runs |
|---|---|---|
| n1 | 10.22.146.112 | gateway, primary broker, probe and `verify.sh` |
| n2 | 10.22.146.113 | failover broker (the failed node) |
| n3 | 10.22.146.114 | — |

## Timeline (UTC, from `chaos-events.csv` and `probe-search.csv`)

| Time | Event |
|---|---|
| 16:43:36.666 | First probe request (`GET http://10.22.146.112/api/search?q=whale`) |
| 16:43:46.568 | `chaos.sh crash a n2 node`: every container of n2 killed at once (`docker kill`: worker, Consul agent, broker) |
| 16:46:41.060 | `chaos.sh recover a n2 node`: the containers of n2 started again |
| 16:47:48.332 | Last probe request |

Fault type: controlled abrupt process stop of the whole node (`docker kill`), not a network
disconnection. n2 was down for 174.5 s.

## Results

| Check | Result | File |
|---|---|---|
| Integrity before the fault | 20/20 books OK, 20 searchable, 20/20 searches answered, DLQ empty: `INTACT` | `integrity-before.txt` |
| Integrity with n2 down | 12 OK, 8 `UNDER_REPLICATED` (their second copy was on n2), 0 `INACCESSIBLE`, 0 `LOST`, 0 `CORRUPT`; 20 searchable; 20/20 searches gave the same answer as before | `integrity-during.txt`, `integrity-during.csv` |
| Integrity after recovery | 20/20 OK, 20/20 same answers, DLQ empty: `INTACT` | `integrity-after.txt` |
| Availability | 450 requests, 0 failures, longest outage 0 ms | `probe-search-summary.txt`, `probe-search.csv` |

`searches_as_corpus 19/20` in every check is the case whose expected title of book 84 Gutenberg has
edited since the fixed corpus was captured; it is the same before, during and after, so it is not
caused by the fault.

## Node-by-task matrix

`task-matrix.csv` and `book-trail.csv` (from `devops/evidence/TaskMatrix.java` over `logs-n*.log`):
indexing and search ran on the three nodes, but the 20 ingestions all ran on n1, because
`load-corpus.sh` sent every request to the crawler of n1. The matrix of the statement (section 2.2)
needs an ingestion on n2 and n3 as well: in the next session, ingest through their crawlers
(`CRAWLER_URL=http://10.22.146.113:7001 ./devops/deployment/load-corpus.sh`, and n3 likewise).

## Observations

TO FILL by the people in the lab: anything unexpected during the run (retries, errors, manual steps).
