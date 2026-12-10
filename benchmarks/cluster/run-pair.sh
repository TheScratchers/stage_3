#!/usr/bin/env bash
# Paired run of the design A/B benchmark (task M5, documents/cluster.md section 12): the same load on
# Design A and on Design B, one after the other, on the same machines.
#
# Usage, from the repository root of the computer that drives the load (n1 in the lab), after
# `mvn clean verify`, with the corpus mirror running (see samples/bench-books.txt):
#   ./benchmarks/cluster/run-pair.sh <config> <repetition>
#   ./benchmarks/cluster/run-pair.sh 3nodes 2                 # r2: Design B first, then A
#   ./benchmarks/cluster/run-pair.sh 1node 1 --only a --quick # rehearsal of one design
#
# Configurations: 1node (baseline), 2nodes, 3nodes (one worker per node), 3nodes-2w (two workers per
# node: process scaling). Odd repetitions run A then B, even ones B then A, so neither design always
# gets the warmer machines.
#
# The cluster is started by hand on every node: before each design the script prints the node-up and
# monitor-up commands to run (with the run id) and waits for Enter; after it, the monitor-down and
# node-down commands. Each design starts from empty nodes (REMOVE_DATA=1).
#
# Per design it measures, into benchmarks/results/<run id>/:
#   1. ingest-index/   ingestion and indexing of the corpus, with
#      load-indexing/  search load at the same time (search under indexing, section 9.2)
#   2. equivalence-<design>.tsv  answers of the query set, compared with the other design at the end
#   3. load-rest/      search load through the gateway with the index at rest
#   4. freshness/      update of one book until every search instance serves it
#
# Settings (environment variables, all optional):
#   CONSUL_URL       Consul agent of this computer                (default http://localhost:8500)
#   GATEWAY_URL      public API                                   (default http://localhost/api)
#   MIRROR_URL       corpus mirror as the workers reach it        (default http://n1:8080)
#   BOOKS            corpus to ingest and index                   (default samples/bench-books.txt)
#   SEARCH_CLIENTS   concurrency levels at rest                   (default 1,2,4,8,16,32)
#   WARMUP_S / DURATION_S       per level at rest                 (default 10 / 30)
#   INDEXING_CLIENTS / INDEXING_LOAD_S  load during indexing      (default 8 / 30)
#   FRESHNESS_BOOKS  books updated for freshness                  (default samples/books.txt)
#   CRAWLERS, INDEXERS, SEARCHES  comma-separated URLs instead of Consul (local rehearsal)
#   NO_PROMPT=1      do not wait for Enter (cluster already up)
# Options: --only a|b runs one design; --quick uses the 20 sample books and short load levels.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <1node|2nodes|3nodes|3nodes-2w> <repetition> [--only a|b] [--quick]" >&2; exit 2; }
[ $# -ge 2 ] || usage
args="$*"
config="$1"; rep="$2"; shift 2
echo "$rep" | grep -Eq '^[1-9][0-9]*$' || usage
case "$config" in
    1node) nodes="n1"; workers=1 ;;
    2nodes) nodes="n1 n2"; workers=1 ;;
    3nodes) nodes="n1 n2 n3"; workers=1 ;;
    3nodes-2w) nodes="n1 n2 n3"; workers=2 ;;
    *) usage ;;
esac
designs="a b"; [ $((rep % 2)) -eq 0 ] && designs="b a"
quick=0
while [ $# -gt 0 ]; do
    case "$1" in
        --only) [ $# -ge 2 ] || usage; case "$2" in a|b) designs="$2" ;; *) usage ;; esac; shift 2 ;;
        --quick) quick=1; shift ;;
        *) usage ;;
    esac
done

CONSUL_URL="${CONSUL_URL:-http://localhost:8500}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost/api}"
MIRROR_URL="${MIRROR_URL:-http://n1:8080}"
BOOKS="${BOOKS:-samples/bench-books.txt}"
SEARCH_CLIENTS="${SEARCH_CLIENTS:-1,2,4,8,16,32}"
WARMUP_S="${WARMUP_S:-10}"; DURATION_S="${DURATION_S:-30}"
INDEXING_CLIENTS="${INDEXING_CLIENTS:-8}"; INDEXING_LOAD_S="${INDEXING_LOAD_S:-30}"
FRESHNESS_BOOKS="${FRESHNESS_BOOKS:-samples/books.txt}"
if [ "$quick" = "1" ]; then
    BOOKS=samples/books.txt; SEARCH_CLIENTS=1,4; WARMUP_S=2; DURATION_S=5; INDEXING_LOAD_S=5
fi
bench=benchmarks/cluster/target/cluster-bench.jar
load=benchmarks/load-client/target/load-client.jar
for jar in "$bench" "$load"; do
    [ -f "$jar" ] || { echo "$jar not found: run mvn clean verify first" >&2; exit 1; }
done
instances=$(( $(echo "$nodes" | wc -w) * workers ))

pause() {
    [ "${NO_PROMPT:-0}" = "1" ] && return
    read -r -p "$1 Press Enter to continue... " _
}

# Base URLs of a role: from the environment, or the ready instances of the design in Consul.
discover() {
    local role="$1" design="$2" var
    case "$role" in crawler) var=CRAWLERS ;; indexer) var=INDEXERS ;; *) var=SEARCHES ;; esac
    if [ -n "${!var:-}" ]; then echo "${!var}"; return; fi
    for _ in $(seq 1 60); do
        if java -jar "$bench" discover --consul "$CONSUL_URL" --service "$role" --tag "design-$design" \
            --expect "$instances" 2>/dev/null; then return; fi
        sleep 2
    done
    java -jar "$bench" discover --consul "$CONSUL_URL" --service "$role" --tag "design-$design" --expect "$instances"
}

describe_host() {
    echo "host: $(hostname)"
    uname -a
    echo "cpus: $(getconf _NPROCESSORS_ONLN 2>/dev/null || echo "${NUMBER_OF_PROCESSORS:-?}")"
    if command -v free >/dev/null; then free -m; fi
    java -version 2>&1
    echo "git: $(git rev-parse --short HEAD)$(git diff --quiet || echo ' (modified)')"
}

hz_members() {
    local members="" node w
    for node in $nodes; do for w in $(seq 1 "$workers"); do members="$members,$node:$((5700 + w))"; done; done
    echo "${members#,}"
}

print_up() {
    local design="$1" run="$2" node w extra=""
    [ "$config" = "1node" ] && extra="DATALAKE_REPLICAS=1 "
    [ "$design" = "b" ] && extra="${extra}HAZELCAST_MEMBERS=$(hz_members) "
    echo
    echo "=== Design $(echo "$design" | tr '[:lower:]' '[:upper:]'), $config, run $run"
    echo "On every node, from the repository root (nodes must be empty: see the node-down commands):"
    for node in $nodes; do
        for w in $(seq 1 "$workers"); do
            echo "  $node: ${extra}GUTENBERG_BASE_URL=$MIRROR_URL TASK_LOG_SEARCH=false WORKERS_PER_NODE=$workers ./devops/deployment/node-up.sh $design $node $w"
        done
        echo "  $node: ./devops/monitor/monitor-up.sh $node $run"
    done
}

print_down() {
    local design="$1" run="$2" node w
    echo
    echo "Design $design done. On every node:"
    for node in $nodes; do
        echo "  $node: ./devops/monitor/monitor-down.sh $node"
        for w in $(seq "$workers" -1 1); do
            echo "  $node: REMOVE_DATA=1 ./devops/deployment/node-down.sh $design $node $w"
        done
    done
    echo "Then copy benchmarks/results/$run/resources-*.csv of every node into benchmarks/results/$run/ here."
}

run_design() {
    local design="$1" run="$2" out="benchmarks/results/$2" count=sum
    [ "$design" = "b" ] && count=max
    print_up "$design" "$run"
    pause "Start design $design on every node."
    mkdir -p "$out"

    local crawlers indexers searches
    crawlers="$(discover crawler "$design")"; indexers="$(discover indexer "$design")"; searches="$(discover search "$design")"
    describe_host > "$out/host.txt"
    {
        echo "./benchmarks/cluster/run-pair.sh $args   (design $design, order: $designs)"
        echo "BOOKS=$BOOKS MIRROR_URL=$MIRROR_URL GATEWAY_URL=$GATEWAY_URL"
        echo "SEARCH_CLIENTS=$SEARCH_CLIENTS WARMUP_S=$WARMUP_S DURATION_S=$DURATION_S"
        echo "INDEXING_CLIENTS=$INDEXING_CLIENTS INDEXING_LOAD_S=$INDEXING_LOAD_S FRESHNESS_BOOKS=$FRESHNESS_BOOKS"
        echo "crawlers=$crawlers"; echo "indexers=$indexers"; echo "searches=$searches"
        print_up "$design" "$run"
    } > "$out/command.txt"

    echo "1/4 ingest and index $BOOKS, with $INDEXING_CLIENTS search clients for ${INDEXING_LOAD_S}s"
    java -jar "$load" --targets "$GATEWAY_URL" --clients "$INDEXING_CLIENTS" --warmup 0 \
        --duration "$INDEXING_LOAD_S" --out "$out/load-indexing" > "$out/load-indexing.log" 2>&1 &
    local load_pid=$!
    java -jar "$bench" ingest-index --crawlers "$crawlers" --indexers "$indexers" --count "$count" \
        --books "$BOOKS" --out "$out/ingest-index" || { kill "$load_pid" 2>/dev/null; exit 1; }
    wait "$load_pid" || echo "WARNING: load during indexing failed, see $out/load-indexing.log" >&2
    local index_s
    index_s="$(tail -n 1 "$out/ingest-index/ingest-index-summary.csv" | cut -d, -f4)"
    if awk -v i="$index_s" -v l="$INDEXING_LOAD_S" 'BEGIN { exit !(i < l) }'; then
        echo "WARNING: indexing took ${index_s}s, less than INDEXING_LOAD_S=${INDEXING_LOAD_S}s:" \
            "part of load-indexing ran on an index at rest" | tee -a "$out/command.txt" >&2
    fi

    echo "2/4 equivalence capture"
    java -jar "$bench" equivalence capture --gateway "$GATEWAY_URL" --out "$out/equivalence-$design.tsv"

    echo "3/4 search load at rest ($SEARCH_CLIENTS clients)"
    java -jar "$load" --targets "$GATEWAY_URL" --clients "$SEARCH_CLIENTS" --warmup "$WARMUP_S" \
        --duration "$DURATION_S" --out "$out/load-rest"

    echo "4/4 freshness"
    java -jar "$bench" freshness --indexer "${indexers%%,*}" --searches "$searches" \
        --books "$FRESHNESS_BOOKS" --out "$out/freshness" \
        || echo "WARNING: some search instance did not serve an update, see $out/freshness" >&2

    print_down "$design" "$run"
    pause "Stop design $design on every node."
}

runs=()
for design in $designs; do
    run="$(date +%Y%m%d-%H%M)_design-${design}_${config}_r${rep}"
    run_design "$design" "$run"
    runs+=("$design:$run")
done

if [ ${#runs[@]} -eq 2 ]; then
    a="${runs[0]#*:}"; b="${runs[1]#*:}"
    for entry in "${runs[@]}"; do
        printf '%s\n' "${runs[@]}" > "benchmarks/results/${entry#*:}/pair.txt"
    done
    result="$(java -jar "$bench" equivalence compare "benchmarks/results/$a/equivalence-${runs[0]%%:*}.tsv" \
        "benchmarks/results/$b/equivalence-${runs[1]%%:*}.tsv" || true)"
    echo "$result" | tee "benchmarks/results/$a/equivalence.txt" > "benchmarks/results/$b/equivalence.txt"
    echo "$result" | tail -n 1
fi
echo "Runs: ${runs[*]}"
