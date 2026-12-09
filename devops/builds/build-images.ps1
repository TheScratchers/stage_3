# Builds every container image of the cluster (PowerShell / Windows).
#
# Usage, from the repository root, after `mvn clean verify`:
#   .\devops\builds\build-images.ps1
#   $env:IMAGE_TAG = "run42"; .\devops\builds\build-images.ps1
#
# Builds thescratchers/<image>:<IMAGE_TAG> and thescratchers/<image>:latest for the worker, the three
# services, the broker, the gateway and the node monitor. IMAGE_TAG defaults to the short id of the
# current commit, so the image used by every run can be traced back to its source.

$ErrorActionPreference = "Stop"
Set-Location (Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) "..\..")

$tag = if ($env:IMAGE_TAG) { $env:IMAGE_TAG } else { (git rev-parse --short HEAD).Trim() }

foreach ($module in "broker", "crawler-service", "indexer-service", "search-engine-service") {
    if (-not (Test-Path "services\$module\target\$module.jar")) {
        throw "Missing services\$module\target\$module.jar: run mvn clean verify first."
    }
}
if (-not (Test-Path "devops\monitor\target\node-monitor.jar")) {
    throw "Missing devops\monitor\target\node-monitor.jar: run mvn clean verify first."
}

foreach ($image in "worker", "crawler", "indexer", "search", "broker", "gateway", "monitor") {
    Write-Host "Building thescratchers/${image}:$tag"
    # docker reports progress on stderr: only its exit code tells whether it failed.
    $ErrorActionPreference = "Continue"
    docker build --quiet -f devops/builds/Dockerfile --target $image `
        -t "thescratchers/${image}:$tag" -t "thescratchers/${image}:latest" . 2>&1 | ForEach-Object { "$_" }
    $ErrorActionPreference = "Stop"
    if ($LASTEXITCODE -ne 0) { throw "docker build failed for $image" }
}
Write-Host "Done: images tagged $tag and latest"
