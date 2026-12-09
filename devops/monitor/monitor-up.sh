#!/usr/bin/env bash
# Starts the resource monitor of one cluster node in Docker (bash / Linux / macOS / Git Bash).
#
# Usage, from the repository root, after ./devops/builds/build-images.sh:
#   ./devops/monitor/monitor-up.sh <node> [run id]
#   ./devops/monitor/monitor-up.sh n1                          # run id <UTC time>_resources
#   ./devops/monitor/monitor-up.sh n1 20261215-1730_design-a_3nodes_r1   # the same run id on every node
#
# Optional settings (environment variables):
#   MONITOR_INTERVAL  seconds between readings  (default 1)
#   IMAGE_TAG         monitor image to run      (default latest)
#
# Writes benchmarks/results/<run id>/resources-<node>.csv while it runs, and
# resources-summary-<node>.csv when stopped with ./devops/monitor/monitor-down.sh <node>.
# The monitor sees every process of the node (--pid host) and names containers through the Docker
# socket; see devops/monitor/README.md.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <node, e.g. n1> [run id]" >&2; exit 2; }
[ $# -ge 1 ] || usage
node="$1"
run="${2:-$(date -u +%Y%m%d-%H%M%S)_resources}"
echo "$node" | grep -Eq '^n[0-9]+$' || usage
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }
interval="${MONITOR_INTERVAL:-1}"
name="ts-monitor-$node"

if [ -n "$(docker ps -aq --filter "name=^${name}\$")" ]; then
    echo "$name already exists: stop it first with ./devops/monitor/monitor-down.sh $node" >&2
    exit 1
fi

mkdir -p benchmarks/results
# Docker Desktop on Windows needs the Windows form of the path (pwd -W in Git Bash), and Git Bash
# must not rewrite the container paths.
results="$(cd benchmarks/results && (pwd -W 2>/dev/null || pwd))"
owner=()
case "$(uname -s)" in
    Linux) owner=(-e "OWNER=$(id -u):$(id -g)") ;;
esac

MSYS_NO_PATHCONV=1 docker run -d --name "$name" --pid host --cgroupns host \
    -v /var/run/docker.sock:/var/run/docker.sock:ro \
    -v "$results:/results" \
    -e "GIT_COMMIT=$(git rev-parse --short HEAD)" ${owner[@]+"${owner[@]}"} \
    "thescratchers/monitor:${IMAGE_TAG:-latest}" --node "$node" --run "$run" --interval "$interval" >/dev/null

for _ in $(seq 1 20); do
    [ -s "benchmarks/results/$run/resources-$node.csv" ] && break
    sleep 0.5
done
if [ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null)" != "true" ]; then
    echo "The monitor did not start:" >&2
    docker logs "$name" >&2
    docker rm "$name" >/dev/null
    exit 1
fi
echo "Monitoring $node every ${interval} s into benchmarks/results/$run/resources-$node.csv"
echo "Stop: ./devops/monitor/monitor-down.sh $node"
