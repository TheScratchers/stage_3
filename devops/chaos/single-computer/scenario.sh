#!/usr/bin/env bash
# Fault scenarios that keep their meaning on a single computer (documents/report/faults.md, 5.2).
#
# Usage, from the repository root, with one node n1 of three workers already up
# (CLUSTER_NODES=n1 WORKERS_PER_NODE=3, node-up.sh <design> n1 1, 2 and 3):
#   ./devops/chaos/single-computer/scenario.sh <a|b> freeze               # scenario 2
#   ./devops/chaos/single-computer/scenario.sh <a|b> worker-during-load   # scenarios 3 and 4
#   ./devops/chaos/single-computer/scenario.sh <a|b> gateway              # scenario 8
#
# Run id: <yyyyMMdd>_design-<d>_1node-3workers_<scenario>_r<RUN_REPEAT, default 1>. Everything goes to
# benchmarks/results/<run id>/ with the usual files of devops/chaos (chaos-events.csv, probe-search*.csv,
# route-search.csv, integrity-*), plus consul-checks.log (the Consul check transitions of the target)
# and route-by-port.txt (route-by-port.sh, because every worker has the same address here).
#
# These runs do not replace the lab: the three workers share one computer, one Consul server, one
# broker and DATALAKE_REPLICAS=1. They show the mechanism (detection, rerouting, redelivery), not
# tolerance to the loss of a machine.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."

usage() { echo "Usage: $0 <a|b> <freeze|worker-during-load|gateway>" >&2; exit 2; }
[ $# -eq 2 ] || usage
d="$1"; scenario="$2"
case "$d" in a|b) ;; *) usage ;; esac
case "$scenario" in freeze|worker-during-load|gateway) ;; *) usage ;; esac

export WORKERS_PER_NODE=3 CLUSTER_NODES=n1
RUN="$(date +%Y%m%d)_design-${d}_1node-3workers_${scenario}_r${RUN_REPEAT:-1}"
out="benchmarks/results/$RUN"
[ ! -e "$out" ] || { echo "$out already exists: set RUN_REPEAT to another repetition" >&2; exit 1; }
mkdir -p "$out"
G=http://localhost/api
echo "Run $RUN"

now_ms() { date +%s%3N; }
books() { curl -fsS --max-time 2 "$G/search/filters" 2>/dev/null | grep -o '"total_books":[0-9]*' | cut -d: -f2 || true; }
probes() {  # probes <seconds>: client view (probe.sh) and routing (RouteProbe) in the background
    PROBE_DURATION="$1" ./devops/chaos/probe.sh search "$G/search?q=whale" "$RUN" > "$out/probe.out" 2>&1 &
    PROBE_DURATION="$1" java devops/evidence/RouteProbe.java search "$G/search?q=whale" "$RUN" > "$out/route.out" 2>&1 &
}
consul_log() {  # consul_log <service id> <from ISO time>: check transitions of one instance since then
    docker logs -t "ts-$d-n1-w1-consul-1" 2>&1 | grep -E "check=service:$1( |$)" \
        | grep -E "critical|passing|Synced check|Deregistered|added" | awk -v f="$2" '$1 >= f' > "$out/consul-checks.log" || true
}
finish() {
    cp "$out/chaos-events.csv" "$out/chaos-events-n1.csv"
    ./devops/evidence/collect-logs.sh "$RUN" n1
    cat "$out/probe-search-summary.txt"
}
from="$(date -u +%Y-%m-%dT%H:%M:%S)"

case "$scenario" in
freeze)
    # A frozen search worker accepts connections and answers nothing.
    probes 80
    sleep 10
    ./devops/chaos/chaos.sh freeze "$d" n1 worker 2 "$RUN"
    sleep 30
    ./devops/chaos/chaos.sh recover "$d" n1 worker 2 "$RUN"
    wait
    consul_log search-n1-w2 "$from"
    finish
    ./devops/chaos/single-computer/route-by-port.sh "$RUN" 7013
    ;;
gateway)
    # The gateway is the single public entry point; the workers keep answering on their own ports.
    ./devops/chaos/verify.sh before "$RUN" | tail -1 || true
    PROBE_DURATION=80 ./devops/chaos/probe.sh direct-w1 "http://localhost:7003/search?q=whale" "$RUN" > "$out/probe-direct.out" 2>&1 &
    probes 80
    sleep 10
    ./devops/chaos/chaos.sh crash "$d" n1 gateway 1 "$RUN"
    sleep 30
    ./devops/chaos/chaos.sh recover "$d" n1 gateway 1 "$RUN"
    wait
    ./devops/chaos/verify.sh after "$RUN" | tail -1 || true
    finish
    cat "$out/probe-direct-w1-summary.txt"
    ;;
worker-during-load)
    # Worker n1-w2 (its crawler, indexer and search) is killed while the crawl queue holds the corpus.
    [ "$(books)" = "0" ] || { echo "Start from an empty cluster (node-down with REMOVE_DATA=1, node-up)" >&2; exit 1; }
    probes 400
    sleep 5
    grep -v -e '^#' -e '^$' samples/books.txt | tr -d '\r' > "$out/books.txt"
    echo "epoch_ms,book_id,crawler,http,task_id" > "$out/crawl-requests.csv"
    # The fault comes after FAULT_AFTER_REQUESTS (default 10) of the 20 requests are queued, the same
    # point in both designs, so that downloads and updates are in flight on w2 and more are waiting.
    # The requests are spread over the crawlers in turn; after the fault, over w1 and w3 only.
    # (r1 of 20261213 used "at least 4 books searchable" instead, which came too late in Design B.)
    fault_after="${FAULT_AFTER_REQUESTS:-10}"
    i=0; crashed=false
    while read -r id; do
        if [ "$i" -eq "$fault_after" ]; then
            echo "books searchable at the fault: $(books), crawl requests queued: $i" | tee "$out/load.txt"
            ./devops/chaos/chaos.sh crash "$d" n1 worker 2 "$RUN" < /dev/null
            started=$(now_ms); crashed=true
        fi
        if [ "$crashed" = true ]; then port=$((i % 2 == 0 ? 7001 : 7021)); else port=$((7001 + 10 * (i % 3))); fi
        i=$((i + 1))
        body="$(curl -sS -X POST -w ' %{http_code}' "http://localhost:$port/crawl/$id" < /dev/null)"
        echo "$(now_ms),$id,$port,${body##* },$(echo "$body" | grep -o '"task_id":"[^"]*"' | cut -d'"' -f4)" >> "$out/crawl-requests.csv"
    done < "$out/books.txt"
    for _ in $(seq 1 900); do [ "$(books)" -ge 20 ] 2>/dev/null && break; sleep 0.2; done
    echo "books searchable with w2 down: $(books) after $(( $(now_ms) - started )) ms" | tee -a "$out/load.txt"
    ./devops/chaos/verify.sh during "$RUN" | tail -1 || true
    ./devops/chaos/chaos.sh recover "$d" n1 worker 2 "$RUN"
    for _ in $(seq 1 600); do [ "$(books)" -ge 20 ] 2>/dev/null && break; sleep 0.2; done
    sleep 30
    echo "books searchable after recover: $(books)" | tee -a "$out/load.txt"
    ./devops/chaos/verify.sh after "$RUN" | tail -1 || true
    kill %2 2>/dev/null || true
    kill %1 2>/dev/null || true
    wait || true
    consul_log search-n1-w2 "$from"
    finish
    ./devops/chaos/single-computer/route-by-port.sh "$RUN" 7013
    ;;
esac
