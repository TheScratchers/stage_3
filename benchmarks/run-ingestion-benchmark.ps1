# Search Engine SOA - Crawler Service Benchmark Runner (PowerShell / Windows)
# Usage:
#   .\benchmarks\run-ingestion-benchmark.ps1           # Official run: 1, 2, 4 clients, 3 repeats
#   .\benchmarks\run-ingestion-benchmark.ps1 --quick   # Fast verification run (1 repeat)

$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location (Join-Path $ScriptDir "..")

Write-Host "Compiling benchmark test harness..."
mvn -pl services/crawler-service test-compile -q

Write-Host "Starting Ingestion Benchmark..."
mvn -pl services/crawler-service exec:java `
  "-Dexec.mainClass=com.thescratchers.searchengine.crawler.benchmark.IngestionBenchmark" `
  "-Dexec.classpathScope=test" `
  "-Dexec.args=$args"
