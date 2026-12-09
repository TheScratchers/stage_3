# Container images of the cluster (documents/cluster.md, section 3).
#
# Built from the repository root after `mvn clean verify`, which leaves the executable jars in
# services/<service>/target/<service>.jar. Use devops/builds/build-images.sh (or .ps1), or one target:
#   docker build -f devops/builds/Dockerfile --target worker -t thescratchers/worker:dev .
#
# Targets:
#   worker   the single application image: the three role jars and an entrypoint that starts one
#            JVM per role listed in WORKER_ROLES
#   crawler, indexer, search, broker
#            one service per image, for running a role on its own or the broker
#   gateway  Nginx + consul-template: the public /api routes to the ready search instances
#   monitor  the resource monitor of a node (devops/monitor), run by devops/monitor/monitor-up

FROM eclipse-temurin:21-jre AS base
ENV DATA_DIR=/data \
    JAVA_OPTS=-Xmx1g
WORKDIR /app
RUN mkdir -p /data
VOLUME /data

FROM base AS broker
COPY services/broker/target/broker.jar /app/broker.jar
EXPOSE 61616
# The broker binds BROKER_URL; inside a container it must listen on every interface.
ENV BROKER_URL=tcp://0.0.0.0:61616
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/broker.jar"]

FROM base AS crawler
COPY services/crawler-service/target/crawler-service.jar /app/crawler-service.jar
EXPOSE 7001
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/crawler-service.jar"]

FROM base AS indexer
COPY services/indexer-service/target/indexer-service.jar /app/indexer-service.jar
EXPOSE 7002
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/indexer-service.jar"]

FROM base AS search
COPY services/search-engine-service/target/search-engine-service.jar /app/search-engine-service.jar
EXPOSE 7003
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/search-engine-service.jar"]

FROM base AS worker
COPY services/crawler-service/target/crawler-service.jar \
     services/indexer-service/target/indexer-service.jar \
     services/search-engine-service/target/search-engine-service.jar \
     /app/
COPY devops/builds/worker-entrypoint.sh /app/worker-entrypoint.sh
RUN chmod +x /app/worker-entrypoint.sh
ENV WORKER_ROLES=crawler,indexer,search
EXPOSE 7001 7002 7003 5701
ENTRYPOINT ["/app/worker-entrypoint.sh"]

# Resource monitor of a node (devops/monitor/README.md): run with the node's process namespace
# (--pid host) and the Docker socket, so that it sees every process of every container.
FROM base AS monitor
COPY devops/monitor/target/node-monitor.jar /app/node-monitor.jar
ENV JAVA_OPTS="-Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/node-monitor.jar --out /results \"$@\"", "monitor"]

# Gateway (documents/cluster.md, section 8): Nginx whose upstream consul-template renders from the
# passing search instances in Consul. Needs no jar.
FROM hashicorp/consul-template:0.39.1 AS consul-template

FROM nginx:1.27-alpine AS gateway
COPY --from=consul-template /bin/consul-template /usr/local/bin/consul-template
COPY devops/builds/gateway/nginx.conf.ctmpl /etc/nginx/gateway.conf.ctmpl
COPY devops/builds/gateway/gateway-entrypoint.sh /gateway-entrypoint.sh
RUN chmod +x /gateway-entrypoint.sh
ENV CONSUL_HTTP_ADDR=localhost:8500 \
    DESIGN_TAG=design-a
EXPOSE 80
ENTRYPOINT ["/gateway-entrypoint.sh"]
