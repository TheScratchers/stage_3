# Notes

- Failure induced: n2 stopped as a whole node (all its containers) while the corpus was loading
  (`chaos-events-n2.csv`: crash 15:57:29 UTC, recover 15:58:38 UTC).
- Hazelcast members (indexers), from `hazelcast-members.txt`:
  - 15:56:25 size 1 (n1), then 15:56:43 size 3 (n2 and n3 joined).
  - 15:57:28 size 2: n2 left (seen by n1 and n3, about 1 s before the crash timestamp; the clocks of
    the nodes differ by about 1 s).
  - 15:58:40 size 3: n2 rejoined, about 2 s after the recover command.
- Availability: 260 requests, 0 failures (`probe-search-summary.txt`).
- Integrity: `integrity-after.txt` is INTACT. `integrity-during.txt` is NOT INTACT only because the
  crawler of n2 is unreachable while the node is down.
