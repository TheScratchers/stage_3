## 1. Objectives

Stage 2 left a service-oriented system that runs on one computer: a crawler, an indexer and a
search service that exchange events through a broker. Stage 3 asks what changes when that system
has to run on several computers and keep answering when some of them fail.

The objectives of this stage are:

1. **Run the same services on several nodes.** Any worker can take any of the three roles
   (crawler, indexer, search); changing a role is a restart with another `WORKER_ROLES`, with no
   rebuild and no manual file copy.
2. **Route clients only to instances that can answer.** Instances register themselves, a readiness
   check decides which ones receive traffic, and the entry point reacts to instances joining and
   leaving in a few seconds.
3. **Compare two ways of keeping the index.** Design A publishes changes to a copy of the index on
   every node; Design B keeps one distributed index (Hazelcast). Once the copies of Design A have
   converged, both answer the same queries with the same results (a copy can lag briefly behind
   the others), and both are measured under the same load.
4. **Survive failures and show it.** The broker, the gateway, Consul and individual workers are
   stopped on purpose; availability and data integrity are reported separately, and what fails is
   explained, not hidden.
5. **Make every number reproducible.** Each run has an id, a host description for every node, the
   exact commands and the raw measurements, and the logs prove which node did which task.

What is deliberately out of scope: authentication, TLS, geographic distribution and a
production-grade gateway. The gateway, Consul servers and the brokers are single points or small
groups whose failure is part of the experiments (section 11 of the cluster contract, "Remaining
dependencies"), not something the system hides.
