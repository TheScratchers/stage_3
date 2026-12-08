#!/usr/bin/env bash
# Starts one worker of a cluster node in Docker (bash / Linux / macOS).
#
# Usage, from the repository root, after ./devops/builds/build-images.sh:
#   ./devops/deployment/node-up.sh <design> <node> [worker]
#   ./devops/deployment/node-up.sh a n1            # worker n1-w1 (and the n1 broker), Design A
#   ./devops/deployment/node-up.sh b n2            # worker n2-w1 (and the n2 broker), Design B
#   ./devops/deployment/node-up.sh a n1 2          # process scaling: worker n1-w2, ports +10
#   WORKER_ROLES=search ./devops/deployment/node-up.sh a n3
#
# Node addresses come from devops/deployment/cluster.env. Optional settings (environment variables):
#   WORKER_ROLES     roles of the worker              (default crawler,indexer,search)
#   INDEXER_WORKERS  consumer threads of the indexer  (default 2)
#   JAVA_OPTS        JVM options of every role        (default -Xmx1g)
#   IMAGE_TAG        image tag to run                 (default latest)
# Worker w<n> uses the role ports 7001/7002/7003 shifted by 10*(n-1); only w1 starts the broker.
# Waits until every role of the worker answers /health.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

usage() { echo "Usage: $0 <a|b> <node, e.g. n1> [worker number, default 1]" >&2; exit 2; }
[ $# -ge 2 ] || usage
design="$1"; node="$2"; worker="${3:-1}"
case "$design" in a|b) ;; *) usage ;; esac
echo "$node" | grep -Eq '^n[0-9]+$' || usage
echo "$worker" | grep -Eq '^[1-9][0-9]*$' || usage

# shellcheck disable=SC1091
set -a; . devops/deployment/cluster.env; set +a

node_var="$(echo "$node" | tr '[:lower:]' '[:upper:]')_HOST"
node_host="${!node_var:-}"
[ -n "$node_host" ] || { echo "$node_var is not set in devops/deployment/cluster.env" >&2; exit 1; }

export NODE_NAME="$node"
export WORKER_ID="$node-w$worker"
# Other nodes reach this worker at its node address; on a single computer there is no such address.
if [ "$node_host" = "host-gateway" ]; then export ADVERTISE_HOST=""; else export ADVERTISE_HOST="$node_host"; fi
shift_ports=$((10 * (worker - 1)))
export CRAWLER_PORT=$((7001 + shift_ports)) INDEXER_PORT=$((7002 + shift_ports)) SEARCH_PORT=$((7003 + shift_ports))
export HAZELCAST_PORT=$((5701 + worker - 1))

profiles=()
if [ "$worker" -eq 1 ] && echo " $BROKER_NODES " | grep -q " $node "; then
    profiles=(--profile broker)
fi

echo "Starting $WORKER_ID (Design $(echo "$design" | tr '[:lower:]' '[:upper:]'), roles ${WORKER_ROLES:-crawler,indexer,search})"
docker compose -f "devops/deployment/design-$design/compose.yaml" ${profiles[@]+"${profiles[@]}"} up -d

roles="${WORKER_ROLES:-crawler,indexer,search}"
urls=()
case ",$roles," in *,crawler,*) urls+=("http://localhost:$CRAWLER_PORT") ;; esac
case ",$roles," in *,indexer,*) urls+=("http://localhost:$INDEXER_PORT") ;; esac
case ",$roles," in *,search,*) urls+=("http://localhost:$SEARCH_PORT") ;; esac
for url in "${urls[@]}"; do
    for _ in $(seq 1 120); do
        if curl -fsS "$url/health" 2>/dev/null | grep -q '"UP"'; then break; fi
        sleep 0.5
    done
    curl -fsS "$url/health" 2>/dev/null | grep -q '"UP"' || {
        echo "Timed out waiting for $url/health; see: docker logs ts-$design-$WORKER_ID-worker-1" >&2
        exit 1
    }
    echo "  up: $url"
done
echo "Logs: docker logs -f ts-$design-$WORKER_ID-worker-1   Stop: ./devops/deployment/node-down.sh $design $node $worker"
