# Builds

Container images of the cluster (`documents/cluster.md`, section 3), built from the executable jars
that `mvn clean verify` leaves in `services/<service>/target/<service>.jar`.

```bash
mvn clean verify
./devops/builds/build-images.sh          # .\devops\builds\build-images.ps1 on Windows
```

| Image | Content |
|---|---|
| `thescratchers/worker` | The three role jars and `worker-entrypoint.sh`: one JVM per role listed in `WORKER_ROLES` |
| `thescratchers/crawler`, `indexer`, `search` | One service per image, for running a role on its own |
| `thescratchers/broker` | The ActiveMQ broker, listening on `61616` |

Every image is tagged with the short id of the current commit (or `IMAGE_TAG`) and with `latest`,
so the image used by a run can be traced back to its source. All of them are targets of the single
[`Dockerfile`](Dockerfile), based on `eclipse-temurin:21-jre`, with `DATA_DIR=/data` as a volume and
`JAVA_OPTS` (default `-Xmx1g`) passed to every JVM.

## Worker entrypoint

[`worker-entrypoint.sh`](worker-entrypoint.sh) starts the roles of `WORKER_ROLES` (default
`crawler,indexer,search`) with the same environment and prefixes each log line with its role
(`[indexer] ...`). The worker lives as long as all its roles: when one exits, the others are stopped
and the container exits with that status, so the restart policy brings the whole worker back.
`docker stop` is forwarded to every role, which shuts down gracefully. An unknown or repeated role
stops the worker with status 2.

Changing the roles of a worker is a restart with another `WORKER_ROLES`; no rebuild is needed.
