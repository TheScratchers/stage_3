# Starts one worker of a cluster node in Docker (PowerShell / Windows).
#
# Usage, from the repository root, after .\devops\builds\build-images.ps1:
#   .\devops\deployment\node-up.ps1 <design> <node> [worker]
#   .\devops\deployment\node-up.ps1 a n1           # worker n1-w1 (and the n1 broker), Design A
#   .\devops\deployment\node-up.ps1 b n2           # worker n2-w1 (and the n2 broker), Design B
#   .\devops\deployment\node-up.ps1 a n1 2         # process scaling: worker n1-w2, ports +10
#   $env:WORKER_ROLES = "search"; .\devops\deployment\node-up.ps1 a n3
#
# Node addresses come from devops\deployment\cluster.env. Optional settings (environment variables):
#   WORKER_ROLES     roles of the worker              (default crawler,indexer,search)
#   INDEXER_WORKERS  consumer threads of the indexer  (default 2)
#   JAVA_OPTS        JVM options of every role        (default -Xmx1g)
#   IMAGE_TAG        image tag to run                 (default latest)
# Worker w<n> uses the role ports 7001/7002/7003 shifted by 10*(n-1); only w1 starts the broker.
# Waits until every role of the worker answers /health.

param(
    [Parameter(Mandatory = $true)][ValidateSet("a", "b")][string]$Design,
    [Parameter(Mandatory = $true)][ValidatePattern("^n[0-9]+$")][string]$Node,
    [ValidateRange(1, 99)][int]$Worker = 1
)
$ErrorActionPreference = "Stop"
Set-Location (Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "..\..")

$cluster = @{}
foreach ($line in Get-Content "devops\deployment\cluster.env") {
    if ($line -match '^\s*([A-Z0-9_]+)=(.*)$') { $cluster[$Matches[1]] = $Matches[2].Trim().Trim('"') }
}
foreach ($key in $cluster.Keys) { [Environment]::SetEnvironmentVariable($key, $cluster[$key], "Process") }

$nodeHost = $cluster["$($Node.ToUpper())_HOST"]
if (-not $nodeHost) { throw "$($Node.ToUpper())_HOST is not set in devops\deployment\cluster.env" }

$env:NODE_NAME = $Node
$env:WORKER_ID = "$Node-w$Worker"
# Other nodes reach this worker at its node address; on a single computer there is no such address.
$env:ADVERTISE_HOST = if ($nodeHost -eq "host-gateway") { "" } else { $nodeHost }
$shift = 10 * ($Worker - 1)
$env:CRAWLER_PORT = 7001 + $shift
$env:INDEXER_PORT = 7002 + $shift
$env:SEARCH_PORT = 7003 + $shift
$env:HAZELCAST_PORT = 5701 + $Worker - 1

$profileArgs = @()
if ($Worker -eq 1 -and (" " + $cluster["BROKER_NODES"] + " ").Contains(" $Node ")) { $profileArgs = @("--profile", "broker") }

$roles = if ($env:WORKER_ROLES) { $env:WORKER_ROLES } else { "crawler,indexer,search" }
Write-Host "Starting $($env:WORKER_ID) (Design $($Design.ToUpper()), roles $roles)"
# docker compose reports progress on stderr: only its exit code tells whether it failed.
$ErrorActionPreference = "Continue"
docker compose -f "devops/deployment/design-$Design/compose.yaml" @profileArgs up -d 2>&1 | ForEach-Object { "$_" }
$ErrorActionPreference = "Stop"
if ($LASTEXITCODE -ne 0) { throw "docker compose up failed" }

$roleList = $roles -split ',' | ForEach-Object { $_.Trim() }
$urls = @()
if ($roleList -contains "crawler") { $urls += "http://localhost:$($env:CRAWLER_PORT)" }
if ($roleList -contains "indexer") { $urls += "http://localhost:$($env:INDEXER_PORT)" }
if ($roleList -contains "search") { $urls += "http://localhost:$($env:SEARCH_PORT)" }
foreach ($url in $urls) {
    $deadline = (Get-Date).AddSeconds(60)
    while ($true) {
        try { if ((Invoke-RestMethod -Uri "$url/health" -TimeoutSec 2).status -eq "UP") { break } } catch { }
        if ((Get-Date) -gt $deadline) { throw "Timed out waiting for $url/health; see: docker logs ts-$Design-$($env:WORKER_ID)-worker-1" }
        Start-Sleep -Milliseconds 500
    }
    Write-Host "  up: $url"
}
Write-Host "Logs: docker logs -f ts-$Design-$($env:WORKER_ID)-worker-1   Stop: .\devops\deployment\node-down.ps1 $Design $Node $Worker"
