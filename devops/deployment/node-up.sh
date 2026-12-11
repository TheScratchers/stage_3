#!/usr/bin/env bash
# Starts one worker of a cluster node in Docker (bash / Linux / macOS).
#
# Usage, from the repository root, after ./devops/builds/build-images.sh:
#   ./devops/deployment/node-up.sh <design> <node> [worker]
#   ./devops/deployment/node-up.sh a n1            # worker n1-w1 and the infrastructure of n1, Design A
#   ./devops/deployment/node-up.sh b n2            # worker n2-w1 and the infrastructure of n2, Design B
#   ./devops/deployment/node-up.sh a n1 2          # process scaling: worker n1-w2, ports +10
#   WORKER_ROLES=search ./devops/deployment/node-up.sh a n3
#
# Node addresses come from devops/deployment/cluster.env. Optional settings (environment variables):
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

in_list() { echo " $2 " | grep -q " $1 "; }
host_of() { local var; var="$(echo "$1" | tr '[:lower:]' '[:upper:]')_HOST"; echo "${!var:-}"; }

# Nodes that take part: CLUSTER_NODES, or every node of cluster.env.
cluster_nodes="${CLUSTER_NODES:-$(grep -oE '^N[0-9]+_HOST' devops/deployment/cluster.env | sed 's/_HOST$//' | tr 'N\n' 'n ')}"
for n in $cluster_nodes; do
    echo "$n" | grep -Eq '^n[0-9]+$' && [ -n "$(host_of "$n")" ] || {
        echo "CLUSTER_NODES: $n has no address in devops/deployment/cluster.env" >&2; exit 1; }
done
in_list "$node" "$cluster_nodes" || { echo "$node is not in CLUSTER_NODES ($cluster_nodes)" >&2; exit 1; }

export NODE_NAME="$node"
export WORKER_ID="$node-w$worker"
# Other nodes reach this worker at its node address. On a single computer, Consul and the gateway
# reach it through the IPv4 gateway of Docker's bridge network, where the ports are published
# (host.docker.internal would also resolve to an IPv6 address that Nginx tries first).
if [ "$node_host" = "host-gateway" ]; then
    ADVERTISE_HOST="$(docker network inspect bridge -f '{{(index .IPAM.Config 0).Gateway}}' 2>/dev/null || true)"
    export ADVERTISE_HOST="${ADVERTISE_HOST:-host.docker.internal}"
    # A single computer is a single node: it cannot hold a second replica of a book.
    export DATALAKE_REPLICAS="${DATALAKE_REPLICAS:-1}"
else
    export ADVERTISE_HOST="$node_host"
fi
shift_ports=$((10 * (worker - 1)))
export CRAWLER_PORT=$((7001 + shift_ports)) INDEXER_PORT=$((7002 + shift_ports)) SEARCH_PORT=$((7003 + shift_ports))
export HAZELCAST_PORT=$((5701 + worker - 1))

# Design A: every search instance keeps a copy of the index and pulls the changes of every indexer
# and search instance of the cluster (it skips itself). The list is the same on every node.
if [ "$design" = "a" ] && [ -z "${INDEX_PEERS:-}" ]; then
    peers=""
    for n in $cluster_nodes; do
        peer_host="$(host_of "$n")"
        [ "$peer_host" = "host-gateway" ] && peer_host="$ADVERTISE_HOST"
        for i in $(seq 1 "${WORKERS_PER_NODE:-1}"); do
            offset=$((10 * (i - 1)))
            peers="$peers,$peer_host:$((7002 + offset)),$peer_host:$((7003 + offset))"
        done
    done
    # On a single computer every node is the same address: keep each peer once.
    INDEX_PEERS="$(echo "${peers#,}" | tr ',' '\n' | awk '!seen[$0]++' | paste -sd, -)"
    export INDEX_PEERS
fi

# Design B: the indexers are the Hazelcast members and the searches connect to them. The list holds
# the member of every worker of every node (port 5700 + worker number) and is the same on every node.
if [ "$design" = "b" ] && [ -z "${HAZELCAST_MEMBERS:-}" ]; then
    members=""
    for n in $cluster_nodes; do
        member_host="$(host_of "$n")"
        [ "$member_host" = "host-gateway" ] && member_host="$ADVERTISE_HOST"
        for i in $(seq 1 "${WORKERS_PER_NODE:-1}"); do
            members="$members,$member_host:$((5700 + i))"
        done
    done
    # On a single computer every node is the same address: keep each member once.
    HAZELCAST_MEMBERS="$(echo "${members#,}" | tr ',' '\n' | awk '!seen[$0]++' | paste -sd, -)"
    export HAZELCAST_MEMBERS
fi

profiles=()
if [ "$worker" -eq 1 ]; then
    profiles+=(--profile consul)
    in_list "$node" "$BROKER_NODES" && profiles+=(--profile broker)
    [ "$node" = "$GATEWAY_NODE" ] && profiles+=(--profile gateway)
fi

# Consul agent: on one computer a single server; in the lab a server on CONSUL_SERVER_NODES (or a
# client) that advertises the node address and joins the other servers. Only the servers that take part
# count: with -bootstrap-expect=3 and two nodes, Consul would never elect a leader.
if [ "$node_host" = "host-gateway" ]; then
    CONSUL_ARGS="-server -bootstrap-expect=1"
else
    CONSUL_ARGS="-advertise=$node_host"
    servers=0
    for server in $CONSUL_SERVER_NODES; do
        in_list "$server" "$cluster_nodes" || continue
        servers=$((servers + 1))
        [ "$server" = "$node" ] || CONSUL_ARGS="$CONSUL_ARGS -retry-join=$(host_of "$server")"
    done
    [ "$servers" -gt 0 ] || { echo "No node of CONSUL_SERVER_NODES is in CLUSTER_NODES ($cluster_nodes)" >&2; exit 1; }
    in_list "$node" "$CONSUL_SERVER_NODES" && CONSUL_ARGS="-server -bootstrap-expect=$servers $CONSUL_ARGS"
fi
export CONSUL_ARGS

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
if [ "$worker" -eq 1 ] && [ "$node" = "$GATEWAY_NODE" ]; then
    echo "Gateway: http://localhost:${GATEWAY_PORT:-80}/api/search?q=...   Consul UI: http://localhost:8500/ui"
fi
echo "Logs: docker logs -f ts-$design-$WORKER_ID-worker-1   Stop: ./devops/deployment/node-down.sh $design $node $worker"
