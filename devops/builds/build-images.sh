#!/usr/bin/env bash
# Builds every container image of the cluster (bash / Linux / macOS).
#
# Usage, from the repository root, after `mvn clean verify`:
#   ./devops/builds/build-images.sh
#   IMAGE_TAG=run42 ./devops/builds/build-images.sh
#
# Builds thescratchers/<image>:<IMAGE_TAG> and thescratchers/<image>:latest for the worker, the three
# services, the broker, the gateway and the node monitor. IMAGE_TAG defaults to the short id of the
# current commit, so the image used by every run can be traced back to its source.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

IMAGE_TAG="${IMAGE_TAG:-$(git rev-parse --short HEAD)}"

for module in broker crawler-service indexer-service search-engine-service; do
    [ -f "services/$module/target/$module.jar" ] || { echo "Missing services/$module/target/$module.jar: run mvn clean verify first." >&2; exit 1; }
done
[ -f devops/monitor/target/node-monitor.jar ] || { echo "Missing devops/monitor/target/node-monitor.jar: run mvn clean verify first." >&2; exit 1; }

for image in worker crawler indexer search broker gateway monitor; do
    echo "Building thescratchers/$image:$IMAGE_TAG"
    docker build --quiet -f devops/builds/Dockerfile --target "$image" \
        -t "thescratchers/$image:$IMAGE_TAG" -t "thescratchers/$image:latest" .
done
echo "Done: images tagged $IMAGE_TAG and latest"
