# Notes: scenarios 3 and 4, crash of a worker during the load (design B, single computer), r1

- Trigger "at least 4 books searchable" came too late: design B already had **18** searchable at the crash,
  so this is not a crash during the load. Kept as recorded and repeated as `r2`.
- Availability: 109 requests, **1 failure**: an HTTP 500 from the search of w3 at the moment of the crash
  (`task=search ... outcome=failed`). Its Hazelcast client lost the connection to the member of w2.
  Nginx retries only `error timeout http_502 http_503`, so a 500 reaches the client.
- Integrity: `integrity-during` 13 OK, 7 INACCESSIBLE (only on w2), 0 lost. `integrity-after` INTACT.
