#!/usr/bin/env bash
# Search Engine SOA - loads the fixed corpus into a running system (bash / Linux / macOS).
#
# Usage, from the repository root, after ./devops/deployment/start-all.sh:
#   ./devops/deployment/load-corpus.sh                     # the 20 books of samples/books.txt
#   ./devops/deployment/load-corpus.sh path/to/books.txt   # another list, one Gutenberg id per line
#
# Sends POST /ingest/{id} for every book (CRAWLER_PORT, default 7001) and waits until the Indexing
# Service reports them indexed (INDEXER_PORT, default 7002). Books are downloaded from Project
# Gutenberg, or from GUTENBERG_BASE_URL if Ingestion was started with it.
#
# A 503 means the book was stored but its BookDownloaded could not be published (no broker); the
# request is repeated until it succeeds, which publishes the event again without downloading the
# book again (documents/cluster.md, section 7.5). Settings (environment variables, all optional):
#   CRAWLER_URL, INDEXER_URL, SEARCH_URL  services to use, e.g. http://n2:7001 (default http://localhost:<port>)
#   SEARCH_URL                 in a cluster, the public API (e.g. http://10.22.146.112/api): the books are then
#                              counted there (total_books of /search/filters), because every indexer holds only
#                              the part of the books it took from the queue
#   INGEST_RETRIES            attempts after a 503 before giving up on a book (default 10)
#   INGEST_RETRY_DELAY        seconds between those attempts                  (default 3)
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

BOOKS_FILE="${1:-samples/books.txt}"
INGESTION="${CRAWLER_URL:-http://localhost:${CRAWLER_PORT:-7001}}"
INDEXING="${INDEXER_URL:-http://localhost:${INDEXER_PORT:-7002}}"
RETRIES="${INGEST_RETRIES:-10}"
RETRY_DELAY="${INGEST_RETRY_DELAY:-3}"
response="$(mktemp)"
trap 'rm -f "$response" "$response.err"' EXIT
ids=()
while IFS= read -r line || [ -n "$line" ]; do
    ids+=("$line")
done < <(sed -e 's/\r$//' -e 's/^[[:space:]]*//;s/[[:space:]]*$//' "$BOOKS_FILE" | grep -v -e '^#' -e '^$')

echo "Ingesting ${#ids[@]} books through $INGESTION"
# ingest ID: POST /ingest/ID and print its status, repeating it after a 503; fails if it never succeeds.
ingest() {
    local id="$1" attempt=0 code
    while :; do
        code="$(curl -sS -o "$response" -w '%{http_code}' -X POST --max-time 120 "$INGESTION/ingest/$id" 2>"$response.err")" || code=000
        if [ "$code" = "200" ]; then
            printf '  %-6s %s\n' "$id" "$(grep -o '"status":"[a-z_]*"' "$response" | cut -d'"' -f4)"
            return 0
        fi
        if [ "$code" = "503" ] && [ "$attempt" -lt "$RETRIES" ]; then
            attempt=$((attempt + 1))
            printf '  %-6s 503 (broker unavailable), retry %s/%s in %ss\n' "$id" "$attempt" "$RETRIES" "$RETRY_DELAY"
            sleep "$RETRY_DELAY"
            continue
        fi
        printf '  %-6s FAILED (HTTP %s): %s\n' "$id" "$code" "$(cat "$response" "$response.err" 2>/dev/null)"
        return 1
    done
}

failed=0
for id in "${ids[@]}"; do
    ingest "$id" || failed=$((failed + 1))
done

expected=$((${#ids[@]} - failed))
if [ -n "${SEARCH_URL:-}" ]; then
    status_url="$SEARCH_URL/search/filters"; status_key='"total_books"'
else
    status_url="$INDEXING/index/status"; status_key='"books_indexed"'
fi
echo "Waiting until $expected books are indexed ($status_url)"
indexed=0
for _ in $(seq 1 600); do
    indexed="$(curl -fsS "$status_url" 2>/dev/null | grep -o "$status_key:[0-9]*" | cut -d: -f2 || true)"
    [ "${indexed:-0}" -ge "$expected" ] && break
    sleep 0.5
done
if [ "${indexed:-0}" -lt "$expected" ]; then
    echo "Only ${indexed:-0} of $expected books were indexed after 5 minutes" >&2
    exit 1
fi
echo "Done: $indexed books indexed, $failed failed. Try: curl '${SEARCH_URL:-http://localhost:${SEARCH_PORT:-7003}}/search?q=monster'"
[ "$failed" -eq 0 ]
