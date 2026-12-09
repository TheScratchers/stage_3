# Stops the resource monitor of one cluster node started by monitor-up.ps1 (PowerShell / Windows).
#
# Usage, from the repository root:
#   .\devops\monitor\monitor-down.ps1 <node>
#
# The monitor writes resources-summary-<node>.csv next to resources-<node>.csv when it stops.

param(
    [Parameter(Mandatory = $true)][ValidatePattern("^n[0-9]+$")][string]$Node
)
$ErrorActionPreference = "Stop"

$name = "ts-monitor-$Node"
if (-not (docker ps -aq --filter "name=^$name`$")) {
    throw "No monitor is running on $Node ($name)"
}
docker stop -t 15 $name | Out-Null
# docker logs writes the monitor's stderr on stderr: only its exit code tells whether it failed.
$ErrorActionPreference = "Continue"
docker logs $name 2>&1 | Select-Object -Last 3 | ForEach-Object { "$_" }
$ErrorActionPreference = "Stop"
docker rm $name | Out-Null
Write-Host "Stopped $name"
