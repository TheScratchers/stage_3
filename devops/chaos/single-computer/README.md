# Fault tests on a single computer

The fault scenarios of `documents/report/faults.md` (4.2) that keep their meaning on one computer:
2 (freeze of a search worker), 3/4 (crash of a worker during the load) and 8 (crash of the gateway).
Results and their limits: `documents/report/faults.md`, 5.4.1.

## Setup

One node `n1` with three workers of one design (`a` or `b`), on a computer with Docker, after
`mvn clean verify` and `./devops/builds/build-images.sh`:

```bash
export CLUSTER_NODES=n1 WORKERS_PER_NODE=3
for w in 1 2 3; do ./devops/deployment/node-up.sh a n1 $w; done
```

## Scenarios

```bash
./devops/chaos/single-computer/scenario.sh a freeze               # needs the corpus loaded
./devops/chaos/single-computer/scenario.sh a gateway              # needs the corpus loaded
./devops/chaos/single-computer/scenario.sh a worker-during-load   # needs an EMPTY cluster
```

For `worker-during-load`, empty the cluster first:

```bash
for w in 3 2 1; do REMOVE_DATA=1 ./devops/deployment/node-down.sh a n1 $w; done
for w in 1 2 3; do ./devops/deployment/node-up.sh a n1 $w; done
```

`RUN_REPEAT=2` gives the next repetition (`_r2`). `route-by-port.sh <run id> <port>` measures the routing of one
instance by its port (w2 = 7013), because `devops/evidence/Propagation.java` matches instances by host and every
worker has the same host here.
