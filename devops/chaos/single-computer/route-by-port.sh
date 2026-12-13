#!/usr/bin/env bash
# Routing of one search instance, told apart by its port, around the faults of a run (single computer).
#
# Usage, from the repository root:
#   ./devops/chaos/single-computer/route-by-port.sh <run id> <port of the instance, e.g. 7013>
#
# On a single computer every worker has the same address (the Docker bridge gateway), so
# devops/evidence/Propagation.java, which matches the instances by host, cannot tell them apart.
# This reads route-search.csv (RouteProbe) and chaos-events.csv of the run and prints, for every
# fault (crash, stop, freeze) and recover of a worker:
#   - fault:   requests that reached the instance after the fault, how many of them were retried on
#              another instance (X-Upstream-Addr holds two addresses), non-2xx answers, the longest
#              time the probe waited for one answer, and the time of the last request that touched it;
#   - recover: the time from the recover to the first request answered by the instance.
# Writes the same to benchmarks/results/<run id>/route-by-port.txt.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."

[ $# -eq 2 ] || { echo "Usage: $0 <run id> <port>" >&2; exit 2; }
run="$1"; port="$2"
dir="benchmarks/results/$run"
route="$dir/route-search.csv"; events="$dir/chaos-events.csv"
[ -f "$route" ] && [ -f "$events" ] || { echo "Missing $route or $events" >&2; exit 1; }

awk -F, -v port=":$port" '
    FNR == 1 { next }
    FILENAME ~ /chaos-events/ { if ($7 == "worker" || $7 == "gateway") { n++; t[n] = $2; a[n] = $3 } next }
    { ts[++r] = $1; st[r] = $2; up[r] = $3 }
    END {
        for (e = 1; e <= n; e++) {
            end = (e < n) ? t[e + 1] : 9e15
            if (a[e] == "recover") {
                first = -1
                for (i = 1; i <= r; i++) {
                    if (ts[i] < t[e]) continue
                    k = split(up[i], u, ";")
                    if (index(u[k], port) && st[i] ~ /^2/) { first = ts[i] - t[e]; break }
                }
                printf "%s at %d: first answer from %s after %d ms\n", a[e], t[e], port, first
                continue
            }
            hits = 0; retried = 0; bad = 0; last = -1; wait = 0
            for (i = 1; i <= r; i++) {
                if (i > 1 && ts[i] >= t[e] - 15000 && ts[i] < end && ts[i] - ts[i - 1] > wait) wait = ts[i] - ts[i - 1]
                # chaos.sh writes its line after the docker command, so a request sent up to 500 ms
                # before the line may already have met the fault: it counts if it had to be retried.
                if (ts[i] >= t[e] - 500 && ts[i] < end && index(up[i], port) && index(up[i], ";")) retried++
                if (ts[i] < t[e] || ts[i] >= end) continue
                if (st[i] !~ /^2/) bad++
                if (index(up[i], port)) { hits++; last = ts[i] - t[e] }
            }
            printf "%s at %d: %d requests reached %s afterwards, %d retried on another instance, last at %d ms; non-2xx %d; longest wait %d ms\n", \
                a[e], t[e], hits, port, retried, last, bad, wait
        }
    }' "$events" "$route" | tee "$dir/route-by-port.txt"
