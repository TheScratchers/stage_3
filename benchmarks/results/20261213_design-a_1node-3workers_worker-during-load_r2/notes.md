# Notes: scenarios 3 and 4, crash of a worker during the load (design A, single computer), r2

- Same as r1, but `n1-w2` was killed right after 10 of the 20 crawl requests were queued (9 books searchable
  then). The other 10 were queued on w1 and w3. w2 was restarted 4.6 s later.
- Availability: 112 requests, **0 failures**. The one route request in flight on w2 was retried on another
  instance (`route-by-port.txt`). w2 answered again 1.7 s after the restart.
- Integrity: all 20 books searchable 1.3 s after the crash (`load.txt`).
  - `integrity-during`: 17 OK and 3 `INACCESSIBLE` (84, 1661, 76: only on w2, because `DATALAKE_REPLICAS=1` on one
    computer), 0 lost.
  - `integrity-after`: **INTACT**, 0 dead letters.
- w2 held no crawl request or index update at the crash, so no task was taken over in this run.
  Task redelivery was observed only in r1, where it failed.
