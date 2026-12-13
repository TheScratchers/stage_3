#!/usr/bin/env bash
# The paired A/B benchmark on a single computer: baseline 1node and process scaling 1node-2w and 1node-3w
# (one, two and three workers on n1). Physical scaling (2nodes, 3nodes, 3nodes-2w) needs the lab.
#
# Usage, from the repository root, after mvn clean verify and ./devops/builds/build-images.sh, with the corpus
# mirror serving on this computer (java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve
# --dir ~/bench-mirror --port 8080):
#   ./benchmarks/cluster/run-single-computer.sh <repetition> [config ...]
#   ./benchmarks/cluster/run-single-computer.sh 1                       # 1node, 1node-2w and 1node-3w, round 1
#   ./benchmarks/cluster/run-single-computer.sh 2 1node                 # only the baseline, round 2
#
# run-pair.sh runs the node commands itself (LOCAL_NODES=1). The instances are given by their localhost
# ports, because the address they register in Consul (the Docker bridge) is only reachable from the
# containers. The workers reach the mirror at host.docker.internal (MIRROR_URL to change it).
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

[ $# -ge 1 ] || { echo "Usage: $0 <repetition> [1node|1node-2w|1node-3w ...]" >&2; exit 2; }
rep="$1"; shift
configs="${*:-1node 1node-2w 1node-3w}"
export LOCAL_NODES=1 MIRROR_URL="${MIRROR_URL:-http://host.docker.internal:8080}"

for config in $configs; do
    case "$config" in 1node) workers=1 ;; 1node-2w) workers=2 ;; 1node-3w) workers=3 ;;
        *) echo "Unknown configuration $config" >&2; exit 2 ;; esac
    c=""; i=""; s=""
    for w in $(seq 1 "$workers"); do
        o=$((10 * (w - 1)))
        c="$c,http://localhost:$((7001 + o))"; i="$i,http://localhost:$((7002 + o))"; s="$s,http://localhost:$((7003 + o))"
    done
    export CRAWLERS="${c#,}" INDEXERS="${i#,}" SEARCHES="${s#,}"
    echo "=== $config r$rep ($(date +%H:%M))"
    ./benchmarks/cluster/run-pair.sh "$config" "$rep"
done
