# Notes: scenario 2, freeze of a search worker (design B, single computer)

- Fault: `docker pause` of `n1-w2` at 14:57:58.457 UTC, unpaused 30.5 s later (`chaos-events.csv`).
- Client (`probe-search-summary.txt`): 144 requests, **12 failures, longest outage 28 713 ms**. The whole search
  service stopped answering, not just w2. Every probe request timed out after 2 s,
  and the first success came when w2 was unpaused.
- Detection: Consul marked `search-n1-w2` critical **2.2 s** after the freeze (`consul-checks.log`), and the
  gateway stopped sending to w2. That did not help: the searches of w1 and w3 also hung. Two RouteProbe requests
  hit the gateway's 10 s read timeout (`route-by-port.txt`, longest wait 12 016 ms; `logs-n1.log`
  `upstream timed out`).
- Cause: freezing w2 also freezes its indexer, which is a Hazelcast member that owns partitions (and backups)
  of the index. A paused member keeps its TCP connections open, so Hazelcast does not remove it until its
  heartbeat timeout, which keeps the default of 60 s (`HazelcastSettings.java` does not set
  `hazelcast.max.no.heartbeat.seconds`). The membership stayed `size:3` for the whole freeze, and the lookups to
  the partitions of w2 waited.
- After the unpause, w2 answered again 1.3 s later.
- Compare with design A (`20261213_design-a_1node-3workers_freeze_r1`): 0 failures, because each search
  instance reads its own copy of the index.
