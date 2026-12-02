#!/usr/bin/env bash
set -euo pipefail

# Search Engine SOA - Crawler Service Benchmark Runner
# Usage:
#   ./benchmarks/run-ingestion-benchmark.sh           # Official run: 1, 2, 4 clients, 3 repeats
#   ./benchmarks/run-ingestion-benchmark.sh --quick   # Fast verification run (1 repeat)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "Compiling benchmark test harness..."
mvn -pl services/crawler-service test-compile -q

echo "Starting Ingestion Benchmark..."
mvn -pl services/crawler-service exec:java \
  -Dexec.mainClass=com.thescratchers.searchengine.crawler.benchmark.IngestionBenchmark \
  -Dexec.classpathScope=test \
  -Dexec.args="$*"
