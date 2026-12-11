# Starts one worker of a cluster node in Docker (PowerShell / Windows).
#
# Usage, from the repository root, after .\devops\builds\build-images.ps1:
#   .\devops\deployment\node-up.ps1 <design> <node> [worker]
#   .\devops\deployment\node-up.ps1 a n1           # worker n1-w1 and the infrastructure of n1, Design A
#   .\devops\deployment\node-up.ps1 b n2           # worker n2-w1 and the infrastructure of n2, Design B
#   .\devops\deployment\node-up.ps1 a n1 2         # process scaling: worker n1-w2, ports +10
#   $env:WORKER_ROLES = "search"; .\devops\deployment\node-up.ps1 a n3
#
# Node addresses come from devops\deployment\cluster.env. Optional settings (environment variables):
#   WORKER_ROLES     roles of the worker              (default crawler,indexer,search)
#   INDEXER_WORKERS  consumer threads of the indexer  (default 2)
#   DATALAKE_REPLICAS nodes that hold every book     (default 2; 1 on a single computer)
#   INDEX_PEERS      Design A: host:port of every indexer and search instance, for the index copies
#                    (default: built from cluster.env, see WORKERS_PER_NODE)
#   WORKERS_PER_NODE Design A: workers per node to list in INDEX_PEERS (default 1; same on every node)
#   CLUSTER_NODES    nodes that take part, e.g. "n1 n2": Consul waits only for these servers, and INDEX_PEERS
#                    and HAZELCAST_MEMBERS list only these nodes (default: every node of cluster.env;
#                    same on every node)
#   INDEX_MAX_LAG_SECONDS  Design A: lag after which a copy stops being ready (default 10)
#   JAVA_OPTS        JVM options of every role        (default -Xmx1g)
#   IMAGE_TAG        image tag to run                 (default latest)
# Worker w1 also starts the infrastructure of its node: the Consul agent (a server on the nodes of
# CONSUL_SERVER_NODES), the broker on the nodes of BROKER_NODES and the gateway on GATEWAY_NODE.
# Worker w<n> uses the role ports 7001/7002/7003 shifted by 10*(n-1).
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

function Test-InList($item, $list) { return (" " + $list + " ").Contains(" $item ") }

# Nodes that take part: CLUSTER_NODES, or every node of cluster.env.
$clusterNodes = if ($env:CLUSTER_NODES) { @($env:CLUSTER_NODES -split '\s+' | Where-Object { $_ }) } else {
    @($cluster.Keys | Where-Object { $_ -match '^N[0-9]+_HOST$' } | Sort-Object | ForEach-Object { ($_ -replace '_HOST$', '').ToLower() })
}
foreach ($n in $clusterNodes) {
    if ($n -cnotmatch '^n[0-9]+$' -or -not $cluster["$($n.ToUpper())_HOST"]) {
        throw "CLUSTER_NODES: $n has no address in devops\deployment\cluster.env"
    }
}
if ($clusterNodes -notcontains $Node) { throw "$Node is not in CLUSTER_NODES ($clusterNodes)" }

$env:NODE_NAME = $Node
$env:WORKER_ID = "$Node-w$Worker"
# Other nodes reach this worker at its node address. On a single computer, Consul and the gateway
# reach it through the IPv4 gateway of Docker's bridge network, where the ports are published
# (host.docker.internal would also resolve to an IPv6 address that Nginx tries first).
if ($nodeHost -eq "host-gateway") {
    $bridge = (docker network inspect bridge -f '{{(index .IPAM.Config 0).Gateway}}' 2>$null)
    $env:ADVERTISE_HOST = if ($LASTEXITCODE -eq 0 -and $bridge) { "$bridge".Trim() } else { "host.docker.internal" }
    # A single computer is a single node: it cannot hold a second replica of a book.
    if (-not $env:DATALAKE_REPLICAS) { $env:DATALAKE_REPLICAS = "1" }
} else {
    $env:ADVERTISE_HOST = $nodeHost
}
$shift = 10 * ($Worker - 1)
$env:CRAWLER_PORT = 7001 + $shift
$env:INDEXER_PORT = 7002 + $shift
$env:SEARCH_PORT = 7003 + $shift
$env:HAZELCAST_PORT = 5701 + $Worker - 1

# Design A: every search instance keeps a copy of the index and pulls the changes of every indexer
# and search instance of the cluster (it skips itself). The list is the same on every node.
if ($Design -eq "a" -and -not $env:INDEX_PEERS) {
    $perNode = if ($env:WORKERS_PER_NODE) { [int]$env:WORKERS_PER_NODE } else { 1 }
    $peers = @()
    foreach ($key in ($clusterNodes | ForEach-Object { "$($_.ToUpper())_HOST" })) {
        $peerHost = if ($cluster[$key] -eq "host-gateway") { $env:ADVERTISE_HOST } else { $cluster[$key] }
        for ($i = 1; $i -le $perNode; $i++) {
            $offset = 10 * ($i - 1)
            $peers += "$($peerHost):$(7002 + $offset)"
            $peers += "$($peerHost):$(7003 + $offset)"
        }
    }
    # On a single computer every node is the same address: keep each peer once.
    $env:INDEX_PEERS = ($peers | Select-Object -Unique) -join ","
}

# Design B: the indexers are the Hazelcast members and the searches connect to them. The list holds
# the member of every worker of every node (port 5700 + worker number) and is the same on every node.
if ($Design -eq "b" -and -not $env:HAZELCAST_MEMBERS) {
    $perNode = if ($env:WORKERS_PER_NODE) { [int]$env:WORKERS_PER_NODE } else { 1 }
    $members = @()
    foreach ($key in ($clusterNodes | ForEach-Object { "$($_.ToUpper())_HOST" })) {
        $memberHost = if ($cluster[$key] -eq "host-gateway") { $env:ADVERTISE_HOST } else { $cluster[$key] }
        for ($i = 1; $i -le $perNode; $i++) {
            $members += "$($memberHost):$(5700 + $i)"
        }
    }
    # On a single computer every node is the same address: keep each member once.
    $env:HAZELCAST_MEMBERS = ($members | Select-Object -Unique) -join ","
}

$profileArgs = @()
if ($Worker -eq 1) {
    $profileArgs += @("--profile", "consul")
    if (Test-InList $Node $cluster["BROKER_NODES"]) { $profileArgs += @("--profile", "broker") }
    if ($Node -eq $cluster["GATEWAY_NODE"]) { $profileArgs += @("--profile", "gateway") }
}

# Consul agent: on one computer a single server; in the lab a server on CONSUL_SERVER_NODES (or a
# client) that advertises the node address and joins the other servers. Only the servers that take part
# count: with -bootstrap-expect=3 and two nodes, Consul would never elect a leader.
if ($nodeHost -eq "host-gateway") {
    $env:CONSUL_ARGS = "-server -bootstrap-expect=1"
} else {
    $servers = @($cluster["CONSUL_SERVER_NODES"] -split '\s+' | Where-Object { $clusterNodes -contains $_ })
    if (-not $servers) { throw "No node of CONSUL_SERVER_NODES is in CLUSTER_NODES ($clusterNodes)" }
    $consulArgs = "-advertise=$nodeHost"
    foreach ($server in $servers) {
        if ($server -ne $Node) { $consulArgs += " -retry-join=" + $cluster["$($server.ToUpper())_HOST"] }
    }
    if ($servers -contains $Node) { $consulArgs = "-server -bootstrap-expect=$($servers.Count) $consulArgs" }
    $env:CONSUL_ARGS = $consulArgs
}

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
if ($Worker -eq 1 -and $Node -eq $cluster["GATEWAY_NODE"]) {
    $gatewayPort = if ($env:GATEWAY_PORT) { $env:GATEWAY_PORT } else { 80 }
    Write-Host "Gateway: http://localhost:$gatewayPort/api/search?q=...   Consul UI: http://localhost:8500/ui"
}
Write-Host "Logs: docker logs -f ts-$Design-$($env:WORKER_ID)-worker-1   Stop: .\devops\deployment\node-down.ps1 $Design $Node $Worker"
