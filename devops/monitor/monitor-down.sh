#!/usr/bin/env bash
# Stops the resource monitor of one cluster node started by monitor-up.sh (bash / Linux / macOS / Git Bash).
#
# Usage, from the repository root:
#   ./devops/monitor/monitor-down.sh <node>
#
# The monitor writes resources-summary-<node>.csv next to resources-<node>.csv when it stops.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

[ $# -eq 1 ] && echo "$1" | grep -Eq '^n[0-9]+$' || { echo "Usage: $0 <node, e.g. n1>" >&2; exit 2; }
name="ts-monitor-$1"

if [ -z "$(docker ps -aq --filter "name=^${name}\$")" ]; then
    echo "No monitor is running on $1 ($name)" >&2
    exit 1
fi
docker stop -t 15 "$name" >/dev/null
docker logs "$name" 2>&1 | tail -n 3
docker rm "$name" >/dev/null
echo "Stopped $name"
