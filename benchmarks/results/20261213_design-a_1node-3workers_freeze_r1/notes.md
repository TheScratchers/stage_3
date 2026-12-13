# Notes: scenario 2, freeze of a search worker (design A, single computer)

- Fault: `docker pause` of worker `n1-w2` (crawler, indexer and search) at 14:42:55.257 UTC, `docker unpause`
  31.1 s later (`chaos-events.csv`). The run was driven by hand with the same steps as
  `devops/chaos/single-computer/scenario.sh a freeze`, which was written from it.
- Client (`probe-search-summary.txt`): 207 requests, **0 failures**.
- Detection: Consul marked `search-n1-w2` critical at 14:42:56.485, **1.2 s** after the freeze (`consul-checks.log`).
- Routing (`route-by-port.txt`): one RouteProbe request was already on w2 when it froze. It waited the gateway's
  10 s read timeout (gap of 10 014 ms in `route-search.csv`), then Nginx retried it on w1 (`X-Upstream-Addr`
  `172.17.0.1:7013;172.17.0.1:7003`) and it answered 200. No other request reached w2 during the freeze.
  After the unpause, w2 answered again **0.9 s** later.
- `propagation.txt` / `propagation.csv` (Propagation.java) are **not valid here**: the tool matches instances by host,
  and on one computer the three workers share `172.17.0.1`, so its 31 094 ms is the time to the
  last request to *any* worker. Use `route-by-port.txt`, which tells the instances apart by port.
