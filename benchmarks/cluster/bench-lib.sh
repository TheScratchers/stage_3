# shellcheck shell=bash
# Functions shared by the cluster benchmark scripts (run-pair.sh, run-growing.sh): cluster layout of a
# configuration, node commands to print, instance discovery. Sourced from the repository root.

# Layout of a configuration; fails if it is unknown. Sets config, nodes, workers and instances.
set_config() {
    config="$1"
    case "$config" in
        1node) nodes="n1"; workers=1 ;;
        2nodes) nodes="n1 n2"; workers=1 ;;
        3nodes) nodes="n1 n2 n3"; workers=1 ;;
        3nodes-2w) nodes="n1 n2 n3"; workers=2 ;;
        *) return 1 ;;
    esac
    instances=$(( $(echo "$nodes" | wc -w) * workers ))
}

CONSUL_URL="${CONSUL_URL:-http://localhost:8500}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost/api}"
MIRROR_URL="${MIRROR_URL:-http://n1:8080}"
bench=benchmarks/cluster/target/cluster-bench.jar
load=benchmarks/load-client/target/load-client.jar

require_jars() {
    local jar
    for jar in "$bench" "$load"; do
        [ -f "$jar" ] || { echo "$jar not found: run mvn clean verify first" >&2; exit 1; }
    done
}

pause() {
    [ "${NO_PROMPT:-0}" = "1" ] && return
    read -r -p "$1 Press Enter to continue... " _
}

# Base URLs of a role: from the environment, or the ready instances of the design in Consul.
discover() {
    local role="$1" design="$2" var
    case "$role" in crawler) var=CRAWLERS ;; indexer) var=INDEXERS ;; *) var=SEARCHES ;; esac
    if [ -n "${!var:-}" ]; then echo "${!var}"; return; fi
    for _ in $(seq 1 60); do
        if java -jar "$bench" discover --consul "$CONSUL_URL" --service "$role" --tag "design-$design" \
            --expect "$instances" 2>/dev/null; then return; fi
        sleep 2
    done
    java -jar "$bench" discover --consul "$CONSUL_URL" --service "$role" --tag "design-$design" --expect "$instances"
}

describe_host() {
    echo "host: $(hostname)"
    uname -a
    echo "cpus: $(getconf _NPROCESSORS_ONLN 2>/dev/null || echo "${NUMBER_OF_PROCESSORS:-?}")"
    if command -v free >/dev/null; then free -m; fi
    java -version 2>&1
    echo "git: $(git rev-parse --short HEAD)$(git diff --quiet || echo ' (modified)')"
}

hz_members() {
    local members="" node w
    for node in $nodes; do for w in $(seq 1 "$workers"); do members="$members,$node:$((5700 + w))"; done; done
    echo "${members#,}"
}

# print_up DESIGN RUN [MONITOR]: MONITOR=0 leaves out the monitor (it is already running).
print_up() {
    local design="$1" run="$2" monitor="${3:-1}" node w extra=""
    [ "$config" = "1node" ] && extra="DATALAKE_REPLICAS=1 "
    [ "$design" = "b" ] && extra="${extra}HAZELCAST_MEMBERS=$(hz_members) "
    echo
    echo "=== Design $(echo "$design" | tr '[:lower:]' '[:upper:]'), $config, run $run"
    echo "On every node, from the repository root (nodes must be empty: see the node-down commands):"
    for node in $nodes; do
        for w in $(seq 1 "$workers"); do
            echo "  $node: ${extra}GUTENBERG_BASE_URL=$MIRROR_URL TASK_LOG_SEARCH=false WORKERS_PER_NODE=$workers ./devops/deployment/node-up.sh $design $node $w"
        done
        if [ "$monitor" = "1" ]; then echo "  $node: ./devops/monitor/monitor-up.sh $node $run"; fi
    done
}

# print_down DESIGN RUN [MONITOR]: MONITOR=0 keeps the monitor running.
print_down() {
    local design="$1" run="$2" monitor="${3:-1}" node w
    echo
    echo "Design $design done. On every node:"
    for node in $nodes; do
        if [ "$monitor" = "1" ]; then echo "  $node: ./devops/monitor/monitor-down.sh $node"; fi
        for w in $(seq "$workers" -1 1); do
            echo "  $node: REMOVE_DATA=1 ./devops/deployment/node-down.sh $design $node $w"
        done
    done
    if [ "$monitor" = "1" ]; then
        echo "Then copy benchmarks/results/$run/resources-*.csv of every node into benchmarks/results/$run/ here."
    fi
}
