# Notes: scenarios 3 and 4, crash of a worker during the load (design A, single computer), r1

- The 20 crawl requests were queued with `POST /crawl/{id}`, in turn on the three crawlers
  (`crawl-requests.csv`). Worker `n1-w2` (crawler, indexer and search) was killed (`docker kill`) at 14:49:06 UTC,
  when 4 books were searchable (`load.txt`). It was restarted 237 s later.
- Availability: 1010 requests, **0 failures** (`probe-search-summary.txt`).
- **Integrity: NOT INTACT.** Books **74 and 174 were never downloaded** (`integrity-after.csv`: `LOST`, held
  by no crawler) and their two crawl requests ended in `ActiveMQ.DLQ` (`integrity-after-queues.csv`).
  - At the crash, w2 held both requests in its open transaction (message groups `book-74` and `book-174`).
  - The broker dropped that transaction and redelivered the requests (`redeliveryCounter`,
    `scheduledJobId` of the broker's RedeliveryPlugin) to the crawlers of w1 and w3.
  - Both of them refused every redelivery as a duplicate: `ActiveMQMessageConsumer ... suppressing duplicate
    delivery on connection, poison acking`, 8 lines in `logs-n1.log`, 4 in w1 and 4 in w3.
  - After 5 attempts the broker moved the requests to the DLQ.
  - The task was accepted (`202` with a `task_id`) but not completed. No stored book was lost.
  - The requests are still in the DLQ, so they can be queued again.
- This path (redelivery of `crawl.requests`) is shared by both designs: the crawler and the broker are the
  same. The lab runs (`20261211_*_node-during-load_*`) did not exercise it, because `load-corpus.sh` uses
  the synchronous `POST /ingest`.
- Scenario 4 (indexer takeover) was **not exercised**: w2's last index task finished 1 s before the crash.
- The fault trigger ("at least 4 books searchable") came too late in design B. Both designs were repeated as
  `r2` with a fixed trigger (after 10 of the 20 requests were queued).
