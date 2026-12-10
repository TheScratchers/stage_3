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

## Lab data

| Node | Computer | Address | Who | Runs |
|---|---|---|---|---|
| `n1` | first | `10.22.146.112` | Pablo | gateway (port 80), primary broker, Consul server, the probe and `verify.sh` |
| `n2` | second | `10.22.146.113` | Aimar | failover broker, Consul server |
| `n3` | third | `10.22.146.114` | Amado | Consul server |

All three computers have Windows. Use **Git Bash** (installed with Git for Windows) for every command of
this guide, always from the repository root (`stage_3`), unless it says *PowerShell*. The chaos tools
(`chaos.sh`, `verify.sh`, `probe.sh`, `drain.sh`) exist only as bash scripts. Do not use `cmd`.

Run id of the session, the **same string on the three computers** (agree it before starting; change the
time if you start later):

```bash
RUN=20261210-1700_design-a_3nodes_r1
```

Every Git Bash window needs it again (`export RUN=...`): variables are not shared between windows.

## 0. Before the lab (at home)

1. The pull requests needed are merged: the chaos tools and `verify.sh` (#23, #24) for Design A, and the
   Design B indexer and search (#26, #27) for Design B. They are in `main`.
2. Rehearse on one computer with Docker: `node-up.sh a n1`, `load-corpus.sh`, `verify.sh before`,
   `chaos.sh crash a n1 worker` and `recover`, `verify.sh after`, `node-down.sh a n1`. Whatever
   fails should fail here, not in the lab.

## 1. Set up the three computers (all three at the same time)

Do these steps on **each** computer, in this order. Every step says what you must see before going on.

**1.1. Get the code.** Git Bash, in the folder where the repository is (or, if it is not there,
`git clone https://github.com/TheScratchers/stage_3 && cd stage_3`):

```bash
git pull origin main
git log --oneline -1
```

Check: the last line is the same on the three computers.

**1.2. Check the requirements.**

```bash
docker ps          # Docker Desktop must be running: it prints a table (maybe empty), not an error
java -version      # 21
mvn -v             # Maven 3.9
```

If a computer has no Java or Maven, build the images on a computer that has them and move them: there,
`docker save -o ts-images.tar $(docker images --format '{{.Repository}}:{{.Tag}}' | grep thescratchers)`
and on the others `docker load -i ts-images.tar`; then skip 1.4 and 1.5 on them.

**1.3. Write the addresses of the cluster** (the same command on the three computers; it changes only your
local copy of `cluster.env`: do not commit it):

```bash
sed -i -e 's/^N1_HOST=.*/N1_HOST=10.22.146.112/' -e 's/^N2_HOST=.*/N2_HOST=10.22.146.113/' -e 's/^N3_HOST=.*/N3_HOST=10.22.146.114/' devops/deployment/cluster.env
grep -E "_HOST|NODES" devops/deployment/cluster.env
```

Check: `N1_HOST=10.22.146.112`, `N2_HOST=10.22.146.113`, `N3_HOST=10.22.146.114`, `BROKER_NODES="n1 n2"`,
`CONSUL_SERVER_NODES="n1 n2 n3"`, `GATEWAY_NODE=n1`.

**1.4. Build and test** (several minutes):

```bash
mvn clean verify
```

Check: it ends with `BUILD SUCCESS` (no output at all with `-q`; any `ERROR` or `FAIL` is a problem).

**1.5. Build the Docker images:**

```bash
./devops/builds/build-images.sh
docker images | grep thescratchers
```

Check: it ends with `Done: images tagged <commit> and latest`, and the list shows `worker`, `gateway`,
`broker`, `consul` and `monitor`. If it fails with `invalid file request ... .jar` (a repository inside
OneDrive), copy and put back every jar of `services/*/target/` and `devops/*/target/` and run it again.

**1.6. Open the firewall.** Windows blocks incoming connections, so the nodes would not see each other
and Consul would not form its cluster. In a **PowerShell window as administrator**:

```powershell
New-NetFirewallRule -DisplayName "TheScratchers cluster" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 80,5701-5703,7001-7003,7011-7013,8300-8302,8500,61616
New-NetFirewallRule -DisplayName "TheScratchers cluster udp" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 8301,8302
New-NetFirewallRule -DisplayName "TheScratchers ping" -Direction Inbound -Action Allow -Protocol ICMPv4 -IcmpType 8
```

(The third rule allows `ping`, which Windows blocks by default.) At the end of the session remove them:
`Remove-NetFirewallRule -DisplayName "TheScratchers*"`.

**1.7. Check the network.** In PowerShell, from each computer to the other two (skip your own address):

```powershell
ping 10.22.146.112
ping 10.22.146.113
ping 10.22.146.114
```

Check: replies from both. If one does not answer, the rules of 1.6 are missing on that computer or the
computers are on different networks.

**1.8. Check the clock.** The outage times compare the clock of the computer that injects a fault with
the one of the computer that runs the probe. In PowerShell `w32tm /query /status` must show a recent
*Last Successful Sync Time* and a source other than *Local CMOS Clock*; if not, `w32tm /resync` as
administrator. Then run `date` in Git Bash on the three computers at the same moment: the seconds must
agree within 1 or 2.

**1.9. Record the hardware of the node** for the report (`documents/cluster.md` section 12). Use your own
node name instead of `n1`:

```bash
mkdir -p benchmarks/results/hosts
{ hostname; echo "cpus: $NUMBER_OF_PROCESSORS"; systeminfo | grep -i -E "physical memory|memoria f"; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-n1.txt
```

Linux commands of other documents and their Windows equivalent: `hostname -I` is `ipconfig` (the IPv4 of
the adapter with a default gateway; ignore `vEthernet`, `VirtualBox` and Docker adapters), `timedatectl`
is `w32tm /query /status`, `free -h` is `systeminfo`, and `nc -zv <ip> 7001` is, in PowerShell,
`Test-NetConnection <ip> -Port 7001`.

## 2. Start the cluster (Design A)

**Order matters: start `n1` first** (it runs the gateway and the primary broker), wait for its last line,
then `n2` and `n3`. On each computer, its own node, in Git Bash with `RUN` set:

| Computer | Commands |
|---|---|
| n1 (Pablo) | `export RUN=20261210-1700_design-a_3nodes_r1` then `./devops/deployment/node-up.sh a n1` |
| n2 (Aimar) | `export RUN=20261210-1700_design-a_3nodes_r1` then `./devops/deployment/node-up.sh a n2` |
| n3 (Amado) | `export RUN=20261210-1700_design-a_3nodes_r1` then `./devops/deployment/node-up.sh a n3` |

Check: each ends with `Gateway: ... Logs: ... Stop: ...`, and `docker ps` shows containers named
`ts-a-<node>-w1-...` (worker, consul, and gateway or broker where the node has them).

Optional, to record resource use: `./devops/monitor/monitor-up.sh n1 $RUN` (with the node's own name).

**Check the cluster.** Open `http://10.22.146.112:8500` (Consul). Crawler, indexer and search must
appear on the three nodes, all green (the statement's "at least two instances of each service on
different computers"). If a node is missing or red, wait 30 s; then, from another computer, in PowerShell
`Test-NetConnection 10.22.146.113 -Port 7001` and check the rules of 1.6. Then, on n1:

```bash
curl http://10.22.146.112/api/search?q=whale        # before the corpus: 200 with total 0, or 503 while it starts
```

## 3. Load the corpus and take the healthy baseline (on n1, Pablo)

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
| 2. Start the probe | n1 | `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" $RUN &` |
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
| 3 | Search worker crash | on n2: `chaos.sh crash a n2 worker 1 $RUN` | The gateway stops routing to it; the client sees at most a few failed requests | `probe-search-summary.txt`: longest outage of a few seconds at most (until the gateway stops trying the worker) |
| 4 | Crawler or indexer crash during a load | on n2, during `load-corpus.sh`: `chaos.sh crash a n2 worker 1 $RUN` | Another worker takes the request; no book lost | `integrity-after.txt` `INTACT`; the task moves to another node in the matrix |
| 5 | Primary broker crash | on n1: `chaos.sh crash a n1 broker 1 $RUN`; after recovery, on n2: `./devops/chaos/drain.sh a n2 n1 $RUN` | Clients fail over to n2 and back; nothing left behind | `drain-n2.txt`, broker logs |
| 6 | Gateway crash | on n1: `chaos.sh crash a n1 gateway 1 $RUN` | The public API is down until it returns; workers unaffected | `probe-search-summary.txt` shows the outage |

Do not fail `n1` as a whole node: it runs the gateway, so the probe would only measure the gateway.

**Between tests**, return to a comparable baseline: every container running (`docker ps -a` on each
node) and `verify.sh before` of the next run `INTACT`. If it is not, restart from a clean state on
every node: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a n1`, `node-up.sh`, `load-corpus.sh`.

**Routing times** (statement section 3.3): run scenario 3 with
`java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" $RUN &`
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

What the video needs from the other tasks: nothing but this guide. The benchmark of Design A against
Design B (M5) and the stop-word measurement of Design B (M6) are not shown in the video: they go in the
report. Only the last row (which design is recommended) depends on the M5 numbers; if they are not ready
when you record, record the rest and add that minute at the end.

Tips: keep the probe and Consul side by side on screen; say the run id aloud; cut the waits when
editing. The other scenarios and all the measurements go in the report, not in the video.
