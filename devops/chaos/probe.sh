#!/usr/bin/env bash
# Measures the availability of one URL while faults are injected (bash / Linux / macOS / Git Bash).
#
# Usage, from the repository root:
#   ./devops/chaos/probe.sh <name> <url> [run id]
#   ./devops/chaos/probe.sh search 'http://n1/api/search?q=whale'
#   ./devops/chaos/probe.sh search 'http://n1/api/search?q=whale' 20261215-1730_design-a_3nodes_r1
#
# Sends one request every PROBE_INTERVAL seconds (default 0.2), each limited to PROBE_TIMEOUT
# seconds (default 2), until stopped with Ctrl+C or after PROBE_DURATION seconds (default: no limit).
# Appends one line per request to benchmarks/results/<run id>/probe-<name>.csv:
#   epoch_ms,status,latency_ms,ok
# where status is the HTTP status (000 when there was no answer) and ok is 1 for 2xx. On exit it
# prints and writes probe-<name>-summary.txt: requests, failures and the longest run of failed
# requests (the outage seen by a client, e.g. the failover time). Default run id: <UTC date>_chaos.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <name> <url> [run id]" >&2; exit 2; }
[ $# -ge 2 ] || usage
name="$1"; url="$2"; run="${3:-$(date -u +%Y%m%d)_chaos}"
echo "$name" | grep -Eq '^[A-Za-z0-9_.-]+$' || usage
echo "$run" | grep -Eq '^[A-Za-z0-9_.-]+$' || { echo "The run id may only hold letters, digits, '.', '_' and '-'" >&2; exit 2; }
interval="${PROBE_INTERVAL:-0.2}"; timeout="${PROBE_TIMEOUT:-2}"; duration="${PROBE_DURATION:-0}"

out="benchmarks/results/$run"
mkdir -p "$out"
csv="$out/probe-$name.csv"
[ -f "$csv" ] || echo "epoch_ms,status,latency_ms,ok" > "$csv"

# Milliseconds since the epoch: GNU date, else perl (macOS, Git Bash), else whole seconds.
now_ms() {
    local ms; ms="$(date +%s%3N 2>/dev/null || true)"
    echo "$ms" | grep -Eq '^[0-9]+$' || ms="$(perl -MTime::HiRes=time -e 'printf "%d", time * 1000' 2>/dev/null || true)"
    echo "$ms" | grep -Eq '^[0-9]+$' || ms=$(($(date +%s) * 1000))
    echo "$ms"
}

requests=0; failures=0; run_start=0; worst_ms=0; worst_from=0
finish() {
    if [ "$run_start" -gt 0 ]; then
        local len=$(( $(now_ms) - run_start ))
        [ "$len" -gt "$worst_ms" ] && { worst_ms=$len; worst_from=$run_start; }
    fi
    {
        echo "url=$url"
        echo "requests=$requests failures=$failures"
        echo "longest_outage_ms=$worst_ms starting_at_epoch_ms=$worst_from"
    } | tee "$out/probe-$name-summary.txt"
    exit 0
}
trap finish INT TERM

echo "Probing $url every ${interval}s -> $csv (Ctrl+C to stop)"
started="$(now_ms)"
while :; do
    t0="$(now_ms)"
    status="$(curl -s -o /dev/null -w '%{http_code}' --max-time "$timeout" "$url" 2>/dev/null || true)"
    [ -n "$status" ] || status=000
    t1="$(now_ms)"
    ok=0; case "$status" in 2??) ok=1 ;; esac
    echo "$t0,$status,$((t1 - t0)),$ok" >> "$csv"
    requests=$((requests + 1))
    if [ "$ok" -eq 1 ]; then
        if [ "$run_start" -gt 0 ]; then
            len=$((t0 - run_start))
            [ "$len" -gt "$worst_ms" ] && { worst_ms=$len; worst_from=$run_start; }
            echo "$(date -u +%H:%M:%S) recovered after ${len} ms"
            run_start=0
        fi
    else
        failures=$((failures + 1))
        [ "$run_start" -gt 0 ] || { run_start=$t0; echo "$(date -u +%H:%M:%S) failing (status $status)"; }
    fi
    if [ "$duration" != "0" ] && [ $(( (t1 - started) / 1000 )) -ge "$duration" ]; then finish; fi
    sleep "$interval"
done
