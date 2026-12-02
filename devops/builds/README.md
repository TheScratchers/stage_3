# Builds

Build definitions of the cluster: one container image per service, built from the executable jar
that `mvn clean verify` leaves in `services/<service>/target/<service>.jar`.

Planned for Stage 3: a `Dockerfile` per service (crawler, indexer, search engine and broker) and a
script that builds and tags every image.
