#!/usr/bin/env bash
# Moves the messages left on one broker to the other after a failback (documents/cluster.md, section 7.5).
#
# Usage, from the repository root, on the node whose broker keeps the messages:
#   ./devops/chaos/drain.sh <design> <from node> <to node> [run id]
#   ./devops/chaos/drain.sh a n2 n1 20261215-1730_design-a_3nodes_chaos-broker_r1
#
# Run it once the clients are back on <to node>. It runs BrokerDrain inside the broker container of
# <from node>, which moves every message of crawl.requests and books.downloaded to <to node> without
# losing any, and saves its output to benchmarks/results/<run id>/drain-<from node>.txt.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <a|b> <from node, e.g. n2> <to node, e.g. n1> [run id]" >&2; exit 2; }
[ $# -ge 3 ] || usage
design="$1"; from="$2"; to="$3"
run="${4:-$(date -u +%Y%m%d)_chaos}"
case "$design" in a|b) ;; *) usage ;; esac
echo "$from" | grep -Eq '^n[0-9]+$' || usage
echo "$to" | grep -Eq '^n[0-9]+$' || usage
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }

container="ts-$design-$from-w1-broker-1"
docker inspect "$container" >/dev/null 2>&1 || { echo "No container $container on this computer" >&2; exit 1; }

out="benchmarks/results/$run"
mkdir -p "$out"
{
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) drain $from -> $to"
    docker exec "$container" java -cp /app/broker.jar com.thescratchers.searchengine.broker.BrokerDrain \
        tcp://localhost:61616 "tcp://$to:61616"
} | tee -a "$out/drain-$from.txt"
