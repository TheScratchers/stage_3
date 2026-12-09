#!/usr/bin/env bash
# Entrypoint of the worker image (documents/cluster.md, section 3).
#
# Starts one JVM per role listed in WORKER_ROLES (comma-separated: crawler, indexer, search), each
# with JAVA_OPTS and the same environment, and prefixes every log line with the role. The worker
# lives as long as all its roles: when one of them exits, the others are stopped and the container
# exits with that role's status, so the restart policy brings the whole worker back. A stop signal
# (docker stop) is forwarded to every role, which then shuts down gracefully.
set -uo pipefail

declare -A JARS=(
    [crawler]=/app/crawler-service.jar
    [indexer]=/app/indexer-service.jar
    [search]=/app/search-engine-service.jar
)

roles="${WORKER_ROLES:-crawler,indexer,search}"
pids=()
names=()

stop_all() {
    for pid in "${pids[@]}"; do kill -TERM "$pid" 2>/dev/null; done
    for pid in "${pids[@]}"; do wait "$pid" 2>/dev/null; done
}

trap 'echo "[worker] stopping"; stop_all; exit 0' TERM INT

IFS=',' read -r -a requested <<< "$roles"
for raw in "${requested[@]}"; do
    role="$(echo "$raw" | tr -d '[:space:]')"
    [ -z "$role" ] && continue
    if [ -z "${JARS[$role]+set}" ]; then
        echo "[worker] unknown role '$role' in WORKER_ROLES='$roles' (expected crawler, indexer, search)" >&2
        stop_all
        exit 2
    fi
    for started in "${names[@]}"; do
        if [ "$started" = "$role" ]; then
            echo "[worker] role '$role' is listed twice in WORKER_ROLES='$roles'" >&2
            stop_all
            exit 2
        fi
    done
    # shellcheck disable=SC2086  # JAVA_OPTS is a list of options
    java $JAVA_OPTS -jar "${JARS[$role]}" > >(sed -u "s/^/[$role] /") 2>&1 &
    pids+=("$!")
    names+=("$role")
done

if [ "${#pids[@]}" -eq 0 ]; then
    echo "[worker] WORKER_ROLES is empty: nothing to run" >&2
    exit 2
fi
echo "[worker] ${WORKER_ID:-?} on ${NODE_NAME:-?} started roles: ${names[*]}"

# Wait for the first role to exit, then take the worker down with it.
wait -n "${pids[@]}"
status=$?
for i in "${!pids[@]}"; do
    if ! kill -0 "${pids[$i]}" 2>/dev/null; then
        echo "[worker] role '${names[$i]}' exited with status $status; stopping the worker" >&2
    fi
done
stop_all
exit "$status"
