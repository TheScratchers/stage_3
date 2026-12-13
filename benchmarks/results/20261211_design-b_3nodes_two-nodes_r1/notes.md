# Notes (limit test)

- Failure induced: n2 and n3 stopped as whole nodes at the same time (crash n3 16:02:14 UTC and n2
  16:02:15 UTC; recover 16:03:27 and 16:03:28). Only n1 survived.
- `hazelcast-members.txt` also contains lines from the previous run (15:56-15:58 UTC), because the
  container logs cover the whole design B session. Only the lines from 16:02 UTC belong to this run:
  - 16:02:14 size 2 (first node lost) and 16:02:23 size 1 (second node lost, about 9 s later).
  - 16:03:29 size 2 and 16:03:30 size 3 (both nodes back).
- Availability: 214 requests, 8 failures, longest outage 10.2 s (`probe-search-summary.txt`).
- Integrity: `integrity-after.txt` is NOT INTACT: the 20 books are present (`lost 0`) but only 4 of 20
  searches give the same answer as the baseline, even with the cluster back at 3 members. To explain in
  the report (index partitions possibly lost with two members down and one backup; not yet verified).
