# Delivery

Distributable artifacts of each release: the service jars and images built in
[`../builds`](../builds), with the version they were built from.

Planned for Stage 3: the script that copies the jars of a `mvn clean verify` run into a versioned
`dist/` folder and pushes the images to the registry used by the cluster nodes.
