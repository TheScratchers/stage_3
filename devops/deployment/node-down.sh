#!/usr/bin/env bash
# Stops one worker of a cluster node started by node-up.sh (bash / Linux / macOS).
#
# Usage, from the repository root:
#   ./devops/deployment/node-down.sh <design> <node> [worker]
#   REMOVE_DATA=1 ./devops/deployment/node-down.sh a n1     # also delete its datalake, index and broker store
#
# Stops the worker (and the infrastructure started with it) gracefully. The data is kept in Docker volumes
# and reused by the next node-up of the same worker unless REMOVE_DATA=1.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <a|b> <node, e.g. n1> [worker number, default 1]" >&2; exit 2; }
[ $# -ge 2 ] || usage
design="$1"; node="$2"; worker="${3:-1}"
case "$design" in a|b) ;; *) usage ;; esac

# shellcheck disable=SC1091
set -a; . devops/deployment/cluster.env; set +a
export NODE_NAME="$node" WORKER_ID="$node-w$worker"

flags=()
[ "${REMOVE_DATA:-0}" = "1" ] && flags=(--volumes)
docker compose -f "devops/deployment/design-$design/compose.yaml" --profile consul --profile broker --profile gateway down ${flags[@]+"${flags[@]}"}
echo "Stopped $WORKER_ID"
