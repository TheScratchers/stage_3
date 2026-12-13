# Notes: scenario 8, crash of the gateway (design B, single computer)

- Fault: `docker kill` of the gateway, `docker start` 30.7 s later (`chaos-events.csv`).
- Public API: 136 requests, 13 failures, **longest outage 31 197 ms**. First 200 came 0.3 s after the restart.
- Workers unaffected: direct probe to w1 (`probe-direct-w1-summary.txt`) had 199 requests, **0 failures**.
- Integrity: `integrity-before.txt` and `integrity-after.txt` INTACT.
- Same behaviour as design A: the gateway is the single point of failure of both designs.
