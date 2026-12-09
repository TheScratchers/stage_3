#!/usr/bin/env bash
# Injects one fault into a component of a cluster node started by node-up.sh (bash / Linux / macOS / Git Bash).
#
# Usage, from the repository root, on the node that runs the component:
#   ./devops/chaos/chaos.sh <action> <design> <node> <component> [worker] [run id]
#   ./devops/chaos/chaos.sh crash   a n2 worker            # abrupt failure of worker n2-w1 (SIGKILL)
#   ./devops/chaos/chaos.sh recover a n2 worker            # start it again
#   ./devops/chaos/chaos.sh crash   a n1 broker 1 20261215-1730_design-a_3nodes_r1
#   ./devops/chaos/chaos.sh freeze  a n3 worker            # hangs: alive but not answering
#
# Actions:
#   crash    docker kill: the component dies at once, without a clean shutdown; it stays down
#   stop     docker stop: clean shutdown (deregisters from Consul); it stays down
#   freeze   docker pause: the process is frozen, connections hang instead of being refused
#   recover  docker start / docker unpause: back to running, whatever the fault was
# Components: worker, broker, consul, gateway (the containers of devops/deployment/design-<d>/compose.yaml).
#
# Every action appends one line to benchmarks/results/<run id>/chaos-events.csv:
#   time_utc,epoch_ms,action,design,node,worker,component,container
# so the fault tests (P6) can line the faults up with probe.sh and the logs. Default run id:
# <UTC date>_chaos.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <crash|stop|freeze|recover> <a|b> <node, e.g. n1> <worker|broker|consul|gateway> [worker number] [run id]" >&2; exit 2; }
[ $# -ge 4 ] || usage
action="$1"; design="$2"; node="$3"; component="$4"; worker="${5:-1}"
run="${6:-$(date -u +%Y%m%d)_chaos}"
case "$action" in crash|stop|freeze|recover) ;; *) usage ;; esac
case "$design" in a|b) ;; *) usage ;; esac
case "$component" in worker|broker|consul|gateway) ;; *) usage ;; esac
echo "$node" | grep -Eq '^n[0-9]+$' || usage
echo "$worker" | grep -Eq '^[1-9][0-9]*$' || usage
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }

# Container name given by Docker Compose: project ts-<design>-<worker id>, service, index 1.
container="ts-$design-$node-w$worker-$component-1"
state="$(docker inspect -f '{{.State.Status}}' "$container" 2>/dev/null)" || {
    echo "No container $container on this computer (is $node-w$worker up here, with its $component?)" >&2
    exit 1
}

case "$action" in
    crash)   docker kill "$container" >/dev/null ;;
    stop)    docker stop "$container" >/dev/null ;;
    freeze)  docker pause "$container" >/dev/null ;;
    recover)
        case "$state" in
            paused) docker unpause "$container" >/dev/null ;;
            running) echo "$container is already running" ;;
            *) docker start "$container" >/dev/null ;;
        esac ;;
esac

now_s="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
# Milliseconds since the epoch: GNU date, else perl (macOS, Git Bash), else whole seconds.
now_ms="$(date +%s%3N 2>/dev/null || true)"
echo "$now_ms" | grep -Eq '^[0-9]+$' || now_ms="$(perl -MTime::HiRes=time -e 'printf "%d", time * 1000' 2>/dev/null || true)"
echo "$now_ms" | grep -Eq '^[0-9]+$' || now_ms=$(($(date +%s) * 1000))

out="benchmarks/results/$run"
mkdir -p "$out"
events="$out/chaos-events.csv"
[ -f "$events" ] || echo "time_utc,epoch_ms,action,design,node,worker,component,container" > "$events"
echo "$now_s,$now_ms,$action,$design,$node,$worker,$component,$container" >> "$events"
echo "$now_s $action $container (was $state) -> $events"
