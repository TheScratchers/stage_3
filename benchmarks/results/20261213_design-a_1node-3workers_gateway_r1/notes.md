# Notes: scenario 8, crash of the gateway (design A, single computer)

- Fault: `docker kill` of the gateway at 14:46:29.326 UTC, `docker start` 30.6 s later (`chaos-events.csv`).
- Public API (`probe-search-summary.txt`): 143 requests, 15 failures (status 000, each waiting the 2 s probe
  timeout), **longest outage 30 004 ms**: the API is down for as long as the gateway is. First 200 came 0.4 s
  after the restart.
- Workers unaffected: a second probe straight to the search instance of w1 (`probe-direct-w1-summary.txt`,
  `http://localhost:7003/search?q=whale`) had 208 requests, **0 failures**.
- Integrity: `integrity-before.txt` and `integrity-after.txt` INTACT, 0 dead letters.
- This scenario is the same on one computer as in the lab: the baseline has a single gateway on n1.
