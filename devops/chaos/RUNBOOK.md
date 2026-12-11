# Lab runbook

Three Windows computers. Use **Git Bash** from the repository root for everything (the chaos tools are
bash only), except where it says *PowerShell*. Scripts are described in [`README.md`](README.md),
[`../evidence/README.md`](../evidence/README.md) and [`../deployment/README.md`](../deployment/README.md).

| Node | Computer | Address | Who | Runs |
|---|---|---|---|---|
| `n1` | first | `10.22.146.112` | Pablo | gateway, primary broker, probe, `verify.sh` |
| `n2` | second | `10.22.146.113` | Aimar | failover broker |
| `n3` | third | `10.22.146.114` | Amado | |

Run id, the same on the three computers (`export` it in every Git Bash window):

```bash
export RUN=20261210-1700_design-a_3nodes_r1
```

## 1. Setup (all three, same time)

**1.1 Code.** `git pull origin main` and `git log --oneline -1` (same commit on the three).

**1.2 Requirements.** `docker ps` (Docker Desktop running), `java -version` (21), `mvn -v`.

**1.3 Addresses** (local change, do not commit):

```bash
sed -i -e 's/^N1_HOST=.*/N1_HOST=10.22.146.112/' -e 's/^N2_HOST=.*/N2_HOST=10.22.146.113/' -e 's/^N3_HOST=.*/N3_HOST=10.22.146.114/' devops/deployment/cluster.env
grep -E "_HOST|NODES" devops/deployment/cluster.env
```

**1.4 Build** (minutes). If `build-images` fails with `invalid file request ... .jar` (OneDrive), copy and put
back each jar in `target/` and rerun.

```bash
mvn clean verify
./devops/builds/build-images.sh
```

**1.5 Firewall.** *PowerShell as administrator*:

```powershell
New-NetFirewallRule -DisplayName "TheScratchers cluster" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 80,5701-5703,7001-7003,7011-7013,8300-8302,8500,61616
New-NetFirewallRule -DisplayName "TheScratchers cluster udp" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 8301,8302
New-NetFirewallRule -DisplayName "TheScratchers ping" -Direction Inbound -Action Allow -Protocol ICMPv4 -IcmpType 8
```

At the end: `Remove-NetFirewallRule -DisplayName "TheScratchers*"`.

**1.6 Network.** *PowerShell*: `ping 10.22.146.112`, `ping 10.22.146.113`, `ping 10.22.146.114` (all must answer).

**1.7 Clock.** *PowerShell*: `w32tm /query /status` (recent sync; if not, `w32tm /resync` as admin). Then `date` on
the three at once: within 1–2 s.

**1.8 Hardware** (for the report; use your own node name):

```bash
mkdir -p benchmarks/results/hosts
{ hostname; echo "cpus: $NUMBER_OF_PROCESSORS"; systeminfo | grep -i -E "physical memory|memoria f"; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-n1.txt
```

## 2. Start Design A

**n1 first**, wait for its last line, then n2 and n3. Each one its own node:

```bash
./devops/deployment/node-up.sh a n1      # n2 on the second, n3 on the third
```

Optional (resource use): `./devops/monitor/monitor-up.sh n1 $RUN` (own node name).

Check: `http://10.22.146.112:8500` (Consul) shows crawler, indexer and search green on the three nodes. If
one is missing: *PowerShell* `Test-NetConnection 10.22.146.113 -Port 7001` and recheck 1.5.

## 3. Corpus and baseline (n1)

```bash
SEARCH_URL=http://10.22.146.112/api ./devops/deployment/load-corpus.sh   # SEARCH_URL: counts the books in the whole cluster
./devops/chaos/verify.sh before $RUN          # must end in INTACT
```

`DIFFERS FROM CORPUS` lines are expected (Gutenberg edited some books) and do not count.

Node-by-task matrix, after a few searches through the gateway. Every worker must show `ingest`, `index`
and `search`:

```bash
./devops/evidence/collect-logs.sh $RUN n1                 # on every node, own name
# copy logs-n2.log and logs-n3.log into benchmarks/results/$RUN/ on n1, then on n1:
java devops/evidence/TaskMatrix.java benchmarks/results/$RUN
```

## 4. Fault test (scenario 1: one node lost, required)

`chaos.sh` runs on the computer of the failed node; the probe and `verify.sh` on n1. Do not fail n1 (it runs
the gateway).

| Step | Where | Command |
|---|---|---|
| 1 | n1 | `./devops/chaos/verify.sh before $RUN` |
| 2 | n1 | `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" $RUN &` |
| 3 | n2 | `./devops/chaos/chaos.sh crash a n2 node 1 $RUN` |
| 4 | n1 | `sleep 60`, then `./devops/chaos/verify.sh during $RUN` |
| 5 | n2 | `./devops/chaos/chaos.sh recover a n2 node 1 $RUN` |
| 6 | n1 | `sleep 60`, then `kill %1`, then `./devops/chaos/verify.sh after $RUN` |

Expected: search keeps answering; `during` has books `UNDER_REPLICATED` (none `LOST`) and ends `NOT INTACT`;
`after` ends `INTACT`. Evidence: `probe-search-summary.txt`, `integrity-during.txt`, `integrity-after.txt`.

Other scenarios, same six steps with another step 3 (new `RUN` for each):

| # | Fault | Step 3 | Expected |
|---|---|---|---|
| 2 | Two nodes (limit test) | n2 and n3 within one second: `chaos.sh crash a n2 node 1 $RUN` and `... n3 node ...` | Books on n2+n3 `INACCESSIBLE`, Consul loses quorum; after: no `LOST` |
| 3 | Search worker | n2: `chaos.sh crash a n2 worker 1 $RUN` | Gateway stops routing to it; a few failed requests at most |
| 4 | Crawler/indexer during a load | n2, during `load-corpus.sh` (with `SEARCH_URL`): `chaos.sh crash a n2 worker 1 $RUN` | Another worker takes over; after `INTACT` |
| 5 | Primary broker | n1: `chaos.sh crash a n1 broker 1 $RUN`; after recovery on n2: `./devops/chaos/drain.sh a n2 n1 $RUN` | Failover to n2 and back; `drain-n2.txt` |
| 6 | Gateway | n1: `chaos.sh crash a n1 gateway 1 $RUN` | API down until it returns |

Routing times (scenario 3): use `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" $RUN &`
instead of `probe.sh`, then `java devops/evidence/Propagation.java benchmarks/results/$RUN search`.

**Between tests:** all containers running (`docker ps -a`) and `verify.sh before` `INTACT`. Otherwise reset every
node: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a n1`, `node-up.sh`, `load-corpus.sh` (with `SEARCH_URL`).

## 5. After each test

On every node, own name; on the nodes that injected a fault also copy the events file:

```bash
./devops/evidence/collect-logs.sh $RUN n2
cp benchmarks/results/$RUN/chaos-events.csv benchmarks/results/$RUN/chaos-events-n2.csv
```

Copy those files to `benchmarks/results/$RUN/` on n1 and note in `notes.md` what was done and when. At the
end, `./devops/monitor/monitor-down.sh n1` (own name) and, from n1:

```bash
git checkout -b test/chaos-runs
git add benchmarks/results
git commit -m "test(chaos): design A fault runs of <date>"
git push -u origin test/chaos-runs
```

## 6. Design B

On every node: `./devops/deployment/node-down.sh a n1` (own name), then repeat sections 2–5 with `b`
(`node-up.sh b n1`, `chaos.sh crash b n2 node 1 $RUN`, `RUN=..._design-b_...`). Differences: losing a node also
moves Hazelcast partitions (no data lost with one backup); losing two nodes loses partitions and search
returns incomplete results (`verify.sh during` shows it).

## 7. Video (4–7 min, max 10; unlisted on YouTube; title `[Stage 3] Search Engine Project – TheScratchers (ULPGC)`)

| Time | Shown | Who |
|---|---|---|
| 0:00–2:00 | Three computers and Consul with services on three nodes, both designs | Aimar |
| 2:00–4:30 | Corpus load, searches through the gateway, traffic spread, node-by-task matrix | Amado / Aimar |
| 4:30–6:30 | Scenario 1: probe running, crash of n2, Consul marks it critical, searches keep answering, `verify.sh during`, `recover`, `verify.sh after` `INTACT` | Pablo |
| 6:30–7:00 | Recommended design and why (needs the M5 numbers; add it last if not ready) | All |

Keep the probe and Consul side by side, say the run id aloud, cut the waits when editing.
