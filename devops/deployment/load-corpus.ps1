# Search Engine SOA - loads the fixed corpus into a running system (PowerShell / Windows).
#
# Usage, from the repository root, after .\devops\deployment\start-all.ps1:
#   .\devops\deployment\load-corpus.ps1                    # the 20 books of samples\books.txt
#   .\devops\deployment\load-corpus.ps1 path\to\books.txt  # another list, one Gutenberg id per line
#
# Sends POST /ingest/{id} for every book (CRAWLER_PORT, default 7001) and waits until the Indexing
# Service reports them indexed (INDEXER_PORT, default 7002). Books are downloaded from Project
# Gutenberg, or from GUTENBERG_BASE_URL if Ingestion was started with it.
#
# A 503 means the book was stored but its BookDownloaded could not be published (no broker); the
# request is repeated until it succeeds, which publishes the event again without downloading the
# book again (documents/cluster.md, section 7.5). Settings (environment variables, all optional):
#   CRAWLER_URL, INDEXER_URL, SEARCH_URL  services to use, e.g. http://n2:7001 (default http://localhost:<port>)
#   With SEARCH_URL set, in a cluster (e.g. http://10.22.146.112/api), the books are counted there (total_books of
#   /search/filters): every indexer holds only the part of the books it took from the queue.
#   INGEST_RETRIES            attempts after a 503 before giving up on a book (default 10)
#   INGEST_RETRY_DELAY        seconds between those attempts                  (default 3)

param([string]$BooksFile = "samples\books.txt")
$ErrorActionPreference = "Stop"
Set-Location (Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "..\..")

$ingestion = if ($env:CRAWLER_URL) { $env:CRAWLER_URL } else { "http://localhost:" + $(if ($env:CRAWLER_PORT) { $env:CRAWLER_PORT } else { 7001 }) }
$indexing = if ($env:INDEXER_URL) { $env:INDEXER_URL } else { "http://localhost:" + $(if ($env:INDEXER_PORT) { $env:INDEXER_PORT } else { 7002 }) }
$retries = [int]$(if ($env:INGEST_RETRIES) { $env:INGEST_RETRIES } else { 10 })
$retryDelay = [int]$(if ($env:INGEST_RETRY_DELAY) { $env:INGEST_RETRY_DELAY } else { 3 })
$ids = Get-Content $BooksFile | ForEach-Object { $_.Trim() } | Where-Object { $_ -and -not $_.StartsWith("#") }

Write-Host "Ingesting $($ids.Count) books through $ingestion"
$failed = 0
foreach ($id in $ids) {
    $attempt = 0
    while ($true) {
        try {
            $result = Invoke-RestMethod -Method Post -Uri "$ingestion/ingest/$id" -TimeoutSec 120
            Write-Host ("  {0,-6} {1}" -f $id, $result.status)
            break
        } catch {
            $code = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 0 }
            if ($code -eq 503 -and $attempt -lt $retries) {
                $attempt++
                Write-Host ("  {0,-6} 503 (broker unavailable), retry {1}/{2} in {3}s" -f $id, $attempt, $retries, $retryDelay)
                Start-Sleep -Seconds $retryDelay
                continue
            }
            $failed++
            $detail = if ($_.ErrorDetails.Message) { $_.ErrorDetails.Message } else { $_.Exception.Message }
            Write-Host ("  {0,-6} FAILED (HTTP {1}): {2}" -f $id, $code, $detail)
            break
        }
    }
}

$expected = $ids.Count - $failed
$statusUrl = if ($env:SEARCH_URL) { "$($env:SEARCH_URL)/search/filters" } else { "$indexing/index/status" }
Write-Host "Waiting until $expected books are indexed ($statusUrl)"
$deadline = (Get-Date).AddMinutes(5)
do {
    Start-Sleep -Milliseconds 500
    try {
        $status = Invoke-RestMethod -Uri $statusUrl -TimeoutSec 5
        $indexed = if ($env:SEARCH_URL) { $status.total_books } else { $status.books_indexed }
    } catch { $indexed = 0 }
    if ((Get-Date) -gt $deadline) { throw "Only $indexed of $expected books were indexed after 5 minutes" }
} while ($indexed -lt $expected)
$search = if ($env:SEARCH_URL) { $env:SEARCH_URL } else { "http://localhost:" + $(if ($env:SEARCH_PORT) { $env:SEARCH_PORT } else { 7003 }) }
Write-Host "Done: $indexed books indexed, $failed failed. Try: Invoke-RestMethod '$search/search?q=monster'"
if ($failed -gt 0) { exit 1 }
