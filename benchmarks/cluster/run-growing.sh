#!/usr/bin/env bash
# Growing-index run (task M6): the cost of adding the same batch of books, and of the same queries, on
# top of indexes of increasing size, on Design A and on Design B.
#
# Usage, from the repository root of the computer that drives the load (n1 in the lab), after
# `mvn clean verify`, with the corpus mirror running (see samples/bench-books.txt):
#   ./benchmarks/cluster/run-growing.sh <config> <repetition>
#   ./benchmarks/cluster/run-growing.sh 3nodes 2                  # r2: Design B first, then A
#   ./benchmarks/cluster/run-growing.sh 1node 1 --only a --quick  # rehearsal of one design
#
# Configurations and order of the designs are those of run-pair.sh.
#
# The batch is the first BATCH books of the corpus, and the base of size N the N books after them, so
# the batch is exactly the same text at every size. A book cannot be ingested twice, so every size
# starts from empty nodes: the script prints the node-up and node-down commands and waits for Enter.
# The monitor runs once per design, across all the sizes. The smallest base is not empty because the
# batch would then be indexed by JVMs that have just started, and its time would measure the cold start.
#
# Per design and size it measures, into benchmarks/results/<run id>/size-<N>/:
#   1. base/   ingestion and indexing of the base (skipped at size 0)
#   2. batch/  ingestion and indexing of the batch on top of it
#   3. equivalence-<design>.tsv  answers of the query set, compared with the other design at the end
#   4. load/   search load through the gateway with the index at rest
# and one row per size in benchmarks/results/<run id>/growing.csv.
#
# Settings (environment variables, all optional):
#   CONSUL_URL, GATEWAY_URL, MIRROR_URL, CRAWLERS, INDEXERS, SEARCHES, NO_PROMPT   as in run-pair.sh
#   BOOKS            corpus: batch first, then the bases          (default samples/bench-books.txt)
#   BATCH            books in the batch                           (default 20)
#   SIZES            sizes of the base                            (default 20,100,200,280)
#   SEARCH_CLIENTS   concurrency levels                           (default 1,8)
#   WARMUP_S / DURATION_S       per level                         (default 10 / 30)
#   UP_CMD, DOWN_CMD  commands that start and empty the cluster, run instead of waiting for Enter; they
#                    get the design in $DESIGN (local rehearsal)
# Options: --only a|b runs one design; --quick uses 5 of the sample books on bases of 5, 10 and 15.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."
. benchmarks/cluster/bench-lib.sh

usage() { echo "Usage: $0 <1node|2nodes|3nodes|3nodes-2w> <repetition> [--only a|b] [--quick]" >&2; exit 2; }
[ $# -ge 2 ] || usage
args="$*"
set_config "$1" || usage
rep="$2"; shift 2
echo "$rep" | grep -Eq '^[1-9][0-9]*$' || usage
designs="a b"; [ $((rep % 2)) -eq 0 ] && designs="b a"
quick=0
while [ $# -gt 0 ]; do
    case "$1" in
        --only) [ $# -ge 2 ] || usage; case "$2" in a|b) designs="$2" ;; *) usage ;; esac; shift 2 ;;
        --quick) quick=1; shift ;;
        *) usage ;;
    esac
done

BOOKS="${BOOKS:-samples/bench-books.txt}"
BATCH="${BATCH:-20}"
SIZES="${SIZES:-20,100,200,280}"
SEARCH_CLIENTS="${SEARCH_CLIENTS:-1,8}"
WARMUP_S="${WARMUP_S:-10}"; DURATION_S="${DURATION_S:-30}"
if [ "$quick" = "1" ]; then
    BOOKS=samples/books.txt; BATCH=5; SIZES=5,10,15; WARMUP_S=2; DURATION_S=5
fi
require_jars

mapfile -t corpus < <(grep -E '^[0-9]+' "$BOOKS" | tr -d '\r')
sizes="${SIZES//,/ }"
for size in $sizes; do
    if ! echo "$size" | grep -Eq '^(0|[1-9][0-9]*)$' || [ $((BATCH + size)) -gt ${#corpus[@]} ]; then
        echo "Size $size: expected a number, and $BOOKS has only ${#corpus[@]} books for batch ($BATCH) and base" >&2
        exit 2
    fi
done

# Waits until every search instance serves the given number of books: in Design A the copies pull the
# changes after the indexers count them, and neither the next batch nor the queries may overlap it.
wait_visible() {
    local searches="$1" expected="$2" url total=""
    for url in ${searches//,/ }; do
        for _ in $(seq 1 600); do
            total="$(curl -fsS --max-time 5 "$url/search/filters" 2>/dev/null \
                | grep -oE '"total_books": *[0-9]+' | grep -oE '[0-9]+$' || true)"
            [ "${total:-0}" -eq "$expected" ] && continue 2
            sleep 0.2
        done
        echo "$url serves ${total:-no} books, expected $expected" >&2
        return 1
    done
}

# One row of growing.csv from the summaries of a size.
csv_header() {
    local level columns="base_books,base_ingest_s,base_index_s,batch_books,batch_ingest_s,batch_index_s,batch_index_books_per_s"
    for level in ${SEARCH_CLIENTS//,/ }; do
        columns="$columns,c${level}_errors,c${level}_rps,c${level}_mean_ms,c${level}_p95_ms,c${level}_max_ms"
    done
    echo "$columns"
}
csv_row() {
    local size="$1" dir="$2" base="," batch search
    [ "$size" -gt 0 ] && base="$(tail -n 1 "$dir/base/ingest-index-summary.csv" | cut -d, -f2,4)"
    batch="$(tail -n 1 "$dir/batch/ingest-index-summary.csv" | cut -d, -f1,2,4,5)"
    search="$(tail -n +2 "$dir/load/summary.csv" | tr -d '\r' | cut -d, -f3,4,5,7,9 | paste -sd, -)"
    echo "$size,$base,$batch,$search"
}

cluster() {
    local command="$1" message="$2"
    if [ -n "$command" ]; then DESIGN="$design" bash -c "$command"; else pause "$message"; fi
}

run_size() {
    local design="$1" run="$2" size="$3" monitor_up="$4" monitor_down="$5" count=sum
    [ "$design" = "b" ] && count=max
    local out; out="benchmarks/results/$run/$(printf 'size-%03d' "$size")"
    mkdir -p "$out"
    echo
    echo "##### Base of $size books"
    print_up "$design" "$run" "$monitor_up"
    cluster "${UP_CMD:-}" "Start design $design on every node."

    local crawlers indexers searches
    crawlers="$(discover crawler "$design")"; indexers="$(discover indexer "$design")"; searches="$(discover search "$design")"
    {
        echo "size $size: crawlers=$crawlers indexers=$indexers searches=$searches"
    } >> "benchmarks/results/$run/command.txt"

    printf '%s\n' "${corpus[@]:0:BATCH}" > "$out/batch.txt"
    if [ "$size" -gt 0 ]; then
        printf '%s\n' "${corpus[@]:BATCH:size}" > "$out/base.txt"
        echo "1/4 ingest and index the base ($size books)"
        java -jar "$bench" ingest-index --crawlers "$crawlers" --indexers "$indexers" --count "$count" \
            --books "$out/base.txt" --out "$out/base"
        wait_visible "$searches" "$size"
    fi
    echo "2/4 ingest and index the batch ($BATCH books)"
    java -jar "$bench" ingest-index --crawlers "$crawlers" --indexers "$indexers" --count "$count" \
        --books "$out/batch.txt" --out "$out/batch"
    wait_visible "$searches" $((size + BATCH))

    echo "3/4 equivalence capture"
    java -jar "$bench" equivalence capture --gateway "$GATEWAY_URL" --out "$out/equivalence-$design.tsv"

    echo "4/4 search load ($SEARCH_CLIENTS clients)"
    java -jar "$load" --targets "$GATEWAY_URL" --clients "$SEARCH_CLIENTS" --warmup "$WARMUP_S" \
        --duration "$DURATION_S" --out "$out/load"

    csv_row "$size" "$out" >> "benchmarks/results/$run/growing.csv"
    print_down "$design" "$run" "$monitor_down"
    cluster "${DOWN_CMD:-}" "Stop design $design on every node."
}

run_design() {
    local design="$1" run="$2" out="benchmarks/results/$2" size first=1 last
    last="${sizes##* }"
    mkdir -p "$out"
    describe_host > "$out/host.txt"
    {
        echo "./benchmarks/cluster/run-growing.sh $args   (design $design, order: $designs)"
        echo "BOOKS=$BOOKS BATCH=$BATCH SIZES=$SIZES MIRROR_URL=$MIRROR_URL GATEWAY_URL=$GATEWAY_URL"
        echo "SEARCH_CLIENTS=$SEARCH_CLIENTS WARMUP_S=$WARMUP_S DURATION_S=$DURATION_S"
        print_up "$design" "$run"
    } > "$out/command.txt"
    csv_header > "$out/growing.csv"
    for size in $sizes; do
        run_size "$design" "$run" "$size" "$first" "$([ "$size" = "$last" ] && echo 1 || echo 0)"
        first=0
    done
    echo
    cat "$out/growing.csv"
}

runs=()
for design in $designs; do
    run="$(date +%Y%m%d-%H%M)_design-${design}_${config}-growing_r${rep}"
    run_design "$design" "$run"
    runs+=("$design:$run")
done

if [ ${#runs[@]} -eq 2 ]; then
    first="benchmarks/results/${runs[0]#*:}"; second="benchmarks/results/${runs[1]#*:}"
    printf '%s\n' "${runs[@]}" | tee "$first/pair.txt" > "$second/pair.txt"
    for size in $sizes; do
        dir="$(printf 'size-%03d' "$size")"
        result="$(java -jar "$bench" equivalence compare "$first/$dir/equivalence-${runs[0]%%:*}.tsv" \
            "$second/$dir/equivalence-${runs[1]%%:*}.tsv" || true)"
        echo "$result" | tee "$first/$dir/equivalence.txt" > "$second/$dir/equivalence.txt"
        echo "$dir: $(echo "$result" | tail -n 1)"
    done
fi
echo "Runs: ${runs[*]}"
