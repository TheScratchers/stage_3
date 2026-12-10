#!/usr/bin/env bash
# Data integrity check of the running cluster (statement section 5.3), before, during and after a fault.
#
# Usage, from the repository root, on any computer that reaches the nodes, after mvn clean verify:
#   ./devops/chaos/verify.sh <label> [run id]
#   ./devops/chaos/verify.sh before 20261216-1000_design-a_3nodes_chaos-node_r1
#   ./devops/chaos/verify.sh after  20261216-1000_design-a_3nodes_chaos-node_r1
#
# For every book of samples/books.txt it asks every crawler of cluster.env whether it holds the book,
# compares the SHA-256 of each copy with the expected one, asks the gateway whether search sees it, and
# sends the searches of corpus-search.json through the gateway (IntegrityCheck). Then it
# counts the messages still queued and in ActiveMQ.DLQ on every broker (BrokerQueues). Writes to
# benchmarks/results/<run id>/:
#   integrity-<label>.csv         one line per book: status, holders, unreachable crawlers, search
#   integrity-<label>.txt         totals; ends with INTACT or NOT INTACT
#   integrity-<label>-searches.csv status and checksum of the answer of each search
#   integrity-<label>-queues.csv  broker,queue,messages
# Book statuses: OK, UNDER_REPLICATED, INACCESSIBLE (only on a node that does not answer: temporary),
# CORRUPT, LOST (every crawler answered and none holds it: permanent). Exit code 0 only if every book
# is OK and searchable, every expected search passes and every broker answers with an empty dead letter queue.
# Expected state: run the check with label "before" on the healthy cluster first; every later label
# of the same run compares each copy and each search answer with the ones recorded by it. "before"
# itself only requires every copy of a book to agree and every search to answer: the differences
# from the expected results of corpus-search.json are listed (DIFFERS FROM CORPUS) but do not count,
# because gutenberg.org has edited some books since the fixed corpus was captured. With
# EXPECTED_DIR=samples/books, when the crawlers downloaded from the corpus (GUTENBERG_BASE_URL), the
# copies and the searches must match the corpus exactly.
# Settings: WORKERS_PER_NODE (default 1), DATALAKE_REPLICAS (default 2; 1 on a single computer), EXPECTED_DIR.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <label, e.g. before|during|after> [run id]" >&2; exit 2; }
[ $# -ge 1 ] || usage
label="$1"
run="${2:-$(date -u +%Y%m%d)_chaos}"
echo "$label" | grep -Eq '^[A-Za-z0-9_.-]+$' || usage
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }

checks=devops/integration-test/target/integration-test.jar
broker=services/broker/target/broker.jar
for jar in "$checks" "$broker"; do
    [ -f "$jar" ] || { echo "$jar not found: run mvn clean verify first" >&2; exit 1; }
done

# shellcheck disable=SC1091
set -a; . devops/deployment/cluster.env; set +a
address() { local value="${!1}"; [ "$value" = "host-gateway" ] && echo localhost || echo "$value"; }

single=true
crawlers=""
for var in $(grep -oE '^N[0-9]+_HOST' devops/deployment/cluster.env); do
    [ "${!var}" = "host-gateway" ] || single=false
    for i in $(seq 1 "${WORKERS_PER_NODE:-1}"); do
        crawlers="$crawlers,$(address "$var"):$((7001 + 10 * (i - 1)))"
    done
done
# On a single computer every node is the same address: keep each crawler once.
crawlers="$(echo "${crawlers#,}" | tr ',' '\n' | awk '!seen[$0]++' | paste -sd, -)"
replicas="${DATALAKE_REPLICAS:-$([ "$single" = true ] && echo 1 || echo 2)}"
gateway_var="$(echo "$GATEWAY_NODE" | tr '[:lower:]' '[:upper:]')_HOST"
search="http://$(address "$gateway_var")/api"

out="benchmarks/results/$run"
mkdir -p "$out"
echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) integrity $label: crawlers $crawlers, replicas $replicas, search $search"
reference=()
[ "$label" != "before" ] && [ -f "$out/integrity-before.csv" ] && reference+=(--baseline "$out/integrity-before.csv")
[ -n "${EXPECTED_DIR:-}" ] && reference+=(--expected "$EXPECTED_DIR")
status=0
java -jar "$checks" integrity --crawlers "$crawlers" --search "$search" --replicas "$replicas" \
    --out "$out" --label "$label" ${reference[@]+"${reference[@]}"} || status=1

queues="$out/integrity-$label-queues.csv"
echo "broker,queue,messages" > "$queues"
dlq=0
for node in $BROKER_NODES; do
    var="$(echo "$node" | tr '[:lower:]' '[:upper:]')_HOST"
    # On a single computer only the broker of n1 runs.
    [ "$single" = true ] && [ "$node" != "n1" ] && continue
    if counts="$(java -cp "$broker" com.thescratchers.searchengine.broker.BrokerQueues \
            "tcp://$(address "$var"):61616" 2>/dev/null)"; then
        while IFS=, read -r queue messages; do
            echo "$node,$queue,$messages" >> "$queues"
            [ "$queue" = "ActiveMQ.DLQ" ] && dlq=$((dlq + messages))
        done <<< "$counts"
    else
        echo "$node,unreachable," >> "$queues"
        status=1
    fi
done
cat "$queues"
echo "dead_letters $dlq" | tee -a "$out/integrity-$label.txt"
[ "$dlq" -eq 0 ] || status=1
exit "$status"
