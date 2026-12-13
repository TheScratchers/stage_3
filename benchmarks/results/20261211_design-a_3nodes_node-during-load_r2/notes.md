# Notes

- Repetition of test A.3 (design A, node n2 lost during the load) with the `integrity-after` check.
- Availability: 283 requests, 0 failures (`probe-search-summary.txt`).
- Integrity: `integrity-during.txt` is NOT INTACT only because the crawler of n2 is unreachable while
  the node is down (8 books under-replicated, none lost). `integrity-after.txt` is INTACT: 20 books,
  `lost 0`, `under_replicated 0`, 20 of 20 searches answered.
- The load finished with "20 books indexed, 0 failed" (`load.txt`).
- The crash and recover events of this repetition and the container logs were not saved in this folder
  when the run was committed; see the commit that adds `chaos-events-n2.csv` and the logs, if present.
