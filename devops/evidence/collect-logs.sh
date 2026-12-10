#!/usr/bin/env bash
# Saves the logs of every cluster container of this computer (bash / Linux / macOS / Git Bash).
#
# Usage, from the repository root, on each node after the run:
#   ./devops/evidence/collect-logs.sh <run id> <node>
#   ./devops/evidence/collect-logs.sh 20261215-1730_design-a_3nodes_r1 n2
#
# Writes benchmarks/results/<run id>/logs-<node>.log with the output of the containers of the
# workers of this node: the worker itself and its Consul, broker and gateway (not the node monitor).
# Copy the files of the three nodes into the same directory, then run
# `java devops/evidence/TaskMatrix.java benchmarks/results/<run id>`.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
[ $# -eq 2 ] || { echo "Usage: $0 <run id> <node, e.g. n1>" >&2; exit 2; }
run="$1"; node="$2"
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }
echo "$node" | grep -Eq '^n[0-9]+$' || { echo "The node must look like n1" >&2; exit 2; }
out="benchmarks/results/$run"
mkdir -p "$out"
file="$out/logs-$node.log"
: > "$file"
found=0
for c in $(docker ps -a --filter "name=^ts-.*-$node-w" --format '{{.Names}}'); do
    found=$((found + 1))
    { echo "### container $c"; docker logs --timestamps "$c" 2>&1; } >> "$file"
done
[ "$found" -gt 0 ] || { echo "No ts-*-$node-w* container on this computer" >&2; exit 1; }
echo "$found container(s) -> $file ($(wc -l < "$file") lines)"
