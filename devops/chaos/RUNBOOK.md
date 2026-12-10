# Lab runbook: deployment, fault tests and video

Step-by-step guide for the lab session: what to run on which computer, what each step checks and
what to keep. Every command runs from the repository root. The scripts are described in
[`README.md`](README.md) (faults and integrity), [`../evidence/README.md`](../evidence/README.md)
(node-by-task matrix, routing times) and [`../deployment/README.md`](../deployment/README.md).

What is checked, in short:

- **Availability**: whether a client kept getting answers while a node was down
  (`probe.sh` → `probe-<name>-summary.txt`).
- **Integrity**: whether any book was lost, corrupted or changed its search results
  (`verify.sh` → `integrity-<label>.txt`, ends with `INTACT` or `NOT INTACT`).

Both are reported separately, for Design A first and then Design B.

## 0. Before the lab (at home)

1. The pull requests needed are merged: the chaos tools and `verify.sh` (#23, #24) for Design A,
   and the Design B indexer and search (#26, #27) for Design B.
2. Rehearse on one computer with Docker: `node-up.sh a n1`, `load-corpus.sh`, `verify.sh before`,
   `chaos.sh crash a n1 worker` and `recover`, `verify.sh after`, `node-down.sh a n1`. Whatever
   fails should fail here, not in the lab.

## 1. Set up the three computers

On **each** computer:

```bash
git clone https://github.com/TheScratchers/stage_3 && cd stage_3
mvn clean verify
./devops/builds/build-images.sh
hostname -I          # write down the first address: it is the address of this node
```

Choose which computer is `n1`, `n2` and `n3`. `n1` also runs the gateway (port 80) and the primary
broker, `n2` the failover broker.

Then, on **each** computer:

1. Edit `devops/deployment/cluster.env` and replace `host-gateway` by the real addresses. The file
   must be identical on the three computers:

   ```
   N1_HOST=10.22.140.31
   N2_HOST=10.22.140.32
   N3_HOST=10.22.140.33
   ```

2. Check the clock: `timedatectl` must show `System clock synchronized: yes`. The outage times
   compare the clock of the computer that injects a fault with the one of the computer that runs
   the probe, so unsynchronised clocks make them wrong.
3. Record the hardware of the node for the report (`host.txt`, `documents/cluster.md` section 12):

   ```bash
   mkdir -p benchmarks/results/hosts
   { hostname; nproc; free -h; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-n1.txt
   ```

## 2. Start the cluster (Design A)

Choose the run id of the session, the same on every computer, for example:

```bash
RUN=20261216-1000_design-a_3nodes_r1
```

On each computer, its own node (`n1` on the first, `n2` on the second, `n3` on the third):

```bash
./devops/deployment/node-up.sh a n1
./devops/monitor/monitor-up.sh n1 $RUN
```

**Check:** open `http://<n1 address>:8500` (Consul). Crawler, indexer and search must appear on
the three nodes, all green. This is the statement's "at least two instances of each service on
different computers". If a node is missing, test the connection from another computer, e.g.
`nc -zv <n2 address> 7001`: the ports 80, 7001–7003, 8300–8302, 8500, 61616 (and 5701 for
Design B) must be open between the computers.

## 3. Load the corpus and take the healthy baseline (on n1)

```bash
./devops/deployment/load-corpus.sh
./devops/chaos/verify.sh before $RUN
```

`verify.sh before` must end in `INTACT`. It checks that every book is on `DATALAKE_REPLICAS` (2)
nodes with identical copies, that search sees every book through the gateway, that every search of
`corpus-search.json` answers, and that the dead letter queues are empty. It is also the reference of
the run: `during` and `after` compare with it. `DIFFERS FROM CORPUS` lines are expected (Gutenberg
has edited some books since the corpus was captured) and do not count.

**Node-by-task matrix** (statement section 2.2), after a few searches through the gateway:

```bash
./devops/evidence/collect-logs.sh $RUN n1     # on every node, with its own name
# copy logs-n2.log and logs-n3.log into benchmarks/results/$RUN/ on n1, then on n1:
java devops/evidence/TaskMatrix.java benchmarks/results/$RUN
```

Every worker must show at least one `ingest`, one `index` and one `search`.

## 4. Fault tests

Each test has its own run id and follows the same steps. The probe and `verify.sh` run on `n1`;
`chaos.sh` runs on the computer of the node it fails.

| Step | Where | Command |
|---|---|---|
| 1. Reference | n1 | `./devops/chaos/verify.sh before $RUN` |
| 2. Start the probe | n1 | `./devops/chaos/probe.sh search "http://<n1 address>/api/search?q=whale" $RUN &` |
| 3. Fault | failed node | `./devops/chaos/chaos.sh crash a n2 node 1 $RUN` |
| 4. Wait | | `sleep 60` (the measurement window) |
| 5. Integrity during the fault | n1 | `./devops/chaos/verify.sh during $RUN` |
| 6. Recovery | failed node | `./devops/chaos/chaos.sh recover a n2 node 1 $RUN` |
| 7. Wait | | `sleep 60` |
| 8. Stop the probe | n1 | `kill %1` |
| 9. Integrity after recovery | n1 | `./devops/chaos/verify.sh after $RUN` |

To load work while the fault happens, run `./devops/deployment/load-corpus.sh` again on n1 just
before step 3 (books already present are announced again, not downloaded twice).

The scenarios:

| # | Fault | Command (step 3) | Expected | Evidence |
|---|---|---|---|---|
| 1 | One node lost (required) | on n2: `chaos.sh crash a n2 node 1 $RUN` | Search keeps answering; during: books `UNDER_REPLICATED`, none `LOST` or `INACCESSIBLE`; after: `INTACT` | `probe-search-summary.txt`, `integrity-during.txt`, `integrity-after.txt` |
| 2 | Two nodes lost at once (limit test) | on n2 and n3 within the same second: `chaos.sh crash a n2 node 1 $RUN` / `... n3 node ...` | The books whose two copies were on n2 and n3 are `INACCESSIBLE` while they are down, the others `UNDER_REPLICATED`; the Consul servers lose their quorum (3 servers, 1 left). After: no `LOST` | Same files; write down what failed |
| 3 | Search worker crash | on n2: `chaos.sh crash a n2 worker 1 $RUN` | The gateway stops routing to it; the client sees no failure | `probe-search-summary.txt`: longest outage ≈ 0 |
| 4 | Crawler or indexer crash during a load | on n2, during `load-corpus.sh`: `chaos.sh crash a n2 worker 1 $RUN` | Another worker takes the request; no book lost | `integrity-after.txt` `INTACT`; the task moves to another node in the matrix |
| 5 | Primary broker crash | on n1: `chaos.sh crash a n1 broker 1 $RUN`; after recovery, on n2: `./devops/chaos/drain.sh a n2 n1 $RUN` | Clients fail over to n2 and back; nothing left behind | `drain-n2.txt`, broker logs |
| 6 | Gateway crash | on n1: `chaos.sh crash a n1 gateway 1 $RUN` | The public API is down until it returns; workers unaffected | `probe-search-summary.txt` shows the outage |

Do not fail `n1` as a whole node: it runs the gateway, so the probe would only measure the gateway.

**Between tests**, return to a comparable baseline: every container running (`docker ps -a` on each
node) and `verify.sh before` of the next run `INTACT`. If it is not, restart from a clean state on
every node: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a n1`, `node-up.sh`, `load-corpus.sh`.

**Routing times** (statement section 3.3): run scenario 3 with
`java devops/evidence/RouteProbe.java search "http://<n1 address>/api/search?q=whale" $RUN &`
in place of `probe.sh`, then `java devops/evidence/Propagation.java benchmarks/results/$RUN search`.

## 5. After each test

On every node:

```bash
./devops/evidence/collect-logs.sh $RUN n2           # with the node's own name
cp benchmarks/results/$RUN/chaos-events.csv benchmarks/results/$RUN/chaos-events-n2.csv   # nodes that injected a fault
```

Copy those files into `benchmarks/results/$RUN/` on n1, then write in `benchmarks/results/$RUN/notes.md`
what was done, at what time, and anything unexpected (a cable pulled by hand, a retry, an error).

At the end of the session, on every node `./devops/monitor/monitor-down.sh n1` (with its name), and
from n1 commit the results on a branch and open a pull request:

```bash
git checkout -b test/chaos-runs
git add benchmarks/results
git commit -m "test(chaos): design A fault runs of <date>"
git push -u origin test/chaos-runs
```

## 6. Design B

Stop Design A on every node (`./devops/deployment/node-down.sh a n1`, with its name), then repeat
sections 2 to 5 with `b` in place of `a` (`node-up.sh b n1`, `chaos.sh crash b n2 node 1 $RUN`,
run ids `..._design-b_...`). Expected differences:

- Losing a node also moves Hazelcast partitions; with one backup, no index data is lost.
- Losing two nodes at once loses partitions: search stays ready but returns incomplete results.
  `verify.sh during` reports it (books not searchable, answers different from `before`); it is the
  result of the limit test.

## 7. What to record for the video

Statement section 7.1: both deployments on different hosts, a representative workload, discovery and
healthy routing, a controlled node failure, the surviving instances, and the recovery or data
checks. 4 to 7 minutes, at most 10, unlisted on YouTube with the title
`[Stage 3] Search Engine Project – TheScratchers (ULPGC)`.

| Time | What is shown | Narrator |
|---|---|---|
| 0:00–2:00 | The three computers and Consul with the services on three nodes, in both designs | Aimar |
| 2:00–4:30 | Corpus load, searches through the gateway, traffic spread over the instances, the node-by-task matrix | Amado / Aimar |
| 4:30–6:30 | Scenario 1 of section 4: probe running, `chaos.sh crash ... node` on n2, Consul marks n2 critical, searches keep answering, `verify.sh during` with no loss, `recover`, `verify.sh after` `INTACT` | Pablo |
| 6:30–7:00 | Which design is recommended and why | All |

Tips: keep the probe and Consul side by side on screen; say the run id aloud; cut the waits when
editing. The other scenarios and all the measurements go in the report, not in the video.
