# Stops one worker of a cluster node started by node-up.ps1 (PowerShell / Windows).
#
# Usage, from the repository root:
#   .\devops\deployment\node-down.ps1 <design> <node> [worker]
#   .\devops\deployment\node-down.ps1 a n1 -RemoveData    # also delete its datalake, index and broker store
#
# Stops the worker (and the infrastructure started with it) gracefully. The data is kept in Docker volumes
# and reused by the next node-up of the same worker unless -RemoveData is given.

param(
    [Parameter(Mandatory = $true)][ValidateSet("a", "b")][string]$Design,
    [Parameter(Mandatory = $true)][ValidatePattern("^n[0-9]+$")][string]$Node,
    [ValidateRange(1, 99)][int]$Worker = 1,
    [switch]$RemoveData
)
$ErrorActionPreference = "Stop"
Set-Location (Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "..\..")

foreach ($line in Get-Content "devops\deployment\cluster.env") {
    if ($line -match '^\s*([A-Z0-9_]+)=(.*)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2].Trim().Trim('"'), "Process")
    }
}
$env:NODE_NAME = $Node
$env:WORKER_ID = "$Node-w$Worker"

$flags = @()
if ($RemoveData) { $flags = @("--volumes") }
# docker compose reports progress on stderr: only its exit code tells whether it failed.
$ErrorActionPreference = "Continue"
docker compose -f "devops/deployment/design-$Design/compose.yaml" --profile consul --profile broker --profile gateway down @flags 2>&1 | ForEach-Object { "$_" }
$ErrorActionPreference = "Stop"
if ($LASTEXITCODE -ne 0) { throw "docker compose down failed" }
Write-Host "Stopped $($env:WORKER_ID)"
