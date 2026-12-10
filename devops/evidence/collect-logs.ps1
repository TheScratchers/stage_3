<#
.SYNOPSIS
Saves the logs of every cluster container of this computer (PowerShell).

.DESCRIPTION
Run from the repository root on each node after the run:
  .\devops\evidence\collect-logs.ps1 <run id> <node>
Writes benchmarks\results\<run id>\logs-<node>.log with the output of every container whose name
belong to a worker of the node: worker, Consul, broker and gateway (not the node monitor). Copy the files of the three nodes into
the same directory, then run `java devops/evidence/TaskMatrix.java benchmarks/results/<run id>`.
#>
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$RunId,
    [Parameter(Mandatory = $true, Position = 1)][string]$Node
)
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..\..')
if ($RunId -notmatch '^[A-Za-z0-9_.-]+$') { throw "The run id may only hold letters, digits, '.', '_' and '-'" }
if ($Node -notmatch '^n[0-9]+$') { throw 'The node must look like n1' }
$out = Join-Path 'benchmarks\results' $RunId
New-Item -ItemType Directory -Force $out | Out-Null
$file = Join-Path $out "logs-$Node.log"
Set-Content -Path $file -Value '' -Encoding utf8
$names = @(docker ps -a --filter "name=^ts-.*-$Node-w" --format '{{.Names}}')
if ($names.Count -eq 0) { throw "No ts-*-$Node-w* container on this computer" }
foreach ($c in $names) {
    Add-Content -Path $file -Value "### container $c" -Encoding utf8
    # docker writes the container's stderr to ours: merge it without turning it into errors.
    $ErrorActionPreference = 'Continue'
    docker logs --timestamps $c 2>&1 | ForEach-Object { "$_" } | Add-Content -Path $file -Encoding utf8
    $ErrorActionPreference = 'Stop'
}
Write-Host "$($names.Count) container(s) -> $file"
