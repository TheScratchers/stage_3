# Starts the resource monitor of one cluster node in Docker (PowerShell / Windows).
#
# Usage, from the repository root, after .\devops\builds\build-images.ps1:
#   .\devops\monitor\monitor-up.ps1 <node> [run id]
#   .\devops\monitor\monitor-up.ps1 n1                           # run id <UTC time>_resources
#   .\devops\monitor\monitor-up.ps1 n1 20261215-1730_design-a_3nodes_r1   # the same run id on every node
#   .\devops\monitor\monitor-up.ps1 n1 -Interval 0.5
#
# Writes benchmarks\results\<run id>\resources-<node>.csv while it runs, and
# resources-summary-<node>.csv when stopped with .\devops\monitor\monitor-down.ps1 <node>.
# The monitor sees every process of the node (--pid host) and names containers through the Docker
# socket; see devops\monitor\README.md. IMAGE_TAG selects the image (default latest).

param(
    [Parameter(Mandatory = $true)][ValidatePattern("^n[0-9]+$")][string]$Node,
    [ValidatePattern("^[A-Za-z0-9_.-]+$")][string]$Run = ((Get-Date).ToUniversalTime().ToString("yyyyMMdd-HHmmss") + "_resources"),
    [double]$Interval = 1
)
$ErrorActionPreference = "Stop"
Set-Location (Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "..\..")

$name = "ts-monitor-$Node"
$tag = if ($env:IMAGE_TAG) { $env:IMAGE_TAG } else { "latest" }
if (docker ps -aq --filter "name=^$name`$") {
    throw "$name already exists: stop it first with .\devops\monitor\monitor-down.ps1 $Node"
}

New-Item -ItemType Directory -Force "benchmarks\results" | Out-Null
$results = (Resolve-Path "benchmarks\results").Path
$commit = (git rev-parse --short HEAD).Trim()
$intervalText = $Interval.ToString([Globalization.CultureInfo]::InvariantCulture)

docker run -d --name $name --pid host --cgroupns host `
    -v "/var/run/docker.sock:/var/run/docker.sock:ro" `
    -v "${results}:/results" `
    -e "GIT_COMMIT=$commit" `
    "thescratchers/monitor:$tag" --node $Node --run $Run --interval $intervalText | Out-Null
if ($LASTEXITCODE -ne 0) { throw "docker run failed" }

$csv = "benchmarks\results\$Run\resources-$Node.csv"
for ($i = 0; $i -lt 20; $i++) {
    if ((Test-Path $csv) -and (Get-Item $csv).Length -gt 0) { break }
    Start-Sleep -Milliseconds 500
}
if ((docker inspect -f "{{.State.Running}}" $name) -ne "true") {
    $ErrorActionPreference = "Continue"
    docker logs $name 2>&1 | ForEach-Object { "$_" }
    docker rm $name | Out-Null
    throw "The monitor did not start"
}
Write-Host "Monitoring $Node every $intervalText s into $csv"
Write-Host "Stop: .\devops\monitor\monitor-down.ps1 $Node"
