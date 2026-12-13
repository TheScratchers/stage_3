# Notes: scenarios 3 and 4, crash of a worker during the load (design B, single computer), r2

- `n1-w2` was killed after 10 of the 20 crawl requests were queued (6 books searchable then). It was restarted 4.8 s later.
- Availability: 113 requests, **0 failures**.
- Hazelcast (`logs-n1.log`): `Members {size:2` at 15:02:57.39, i.e. the member of w2 left as soon as it was
  killed (closed connections, unlike the freeze). `size:3` again at 15:03:03.22, 0.7 s after the restart.
- Integrity: all 20 books searchable 1.8 s after the crash.
  - `integrity-during`: 17 OK, 3 INACCESSIBLE (only on w2), 0 lost.
  - `integrity-after`: **INTACT**, 0 dead letters. The index entries of w2's partitions survived through their backups (`HAZELCAST_BACKUP_COUNT=1`).
- w2 held no crawl request at the crash, so the redelivery failure of design A r1 was not exercised here.
