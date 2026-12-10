package com.thescratchers.searchengine.indexer;

import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.ConsulRegistration;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.infrastructure.HealthEndpoints;
import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.RequestTracing;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.indexer.architecture.operations.BookIndexer;
import com.thescratchers.searchengine.indexer.architecture.operations.IndexingService;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexStore;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.broker.BookDownloadedConsumer;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.broker.BookIndexedPublisher;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.ClusterBookSource;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.FileSystemDocumentReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.IngestionLogReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.ReplicatedDocumentReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart.SqliteDatamartStore;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.hazelcast.HazelcastIndexStore;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.web.IndexingController;
import io.javalin.Javalin;
import io.javalin.http.HandlerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point and composition root of the Indexer Service: the only class that knows which adapter
 * implements each port.
 *
 * <p>Configuration: {@code INDEXER_PORT} (default 7002), {@code DATA_DIR}, {@code BROKER_URL}
 * (default {@code tcp://localhost:61616}) and {@code INDEXER_WORKERS} (consumer threads, default 2).
 * The service writes the datamart {@code DATA_DIR/datamarts/datamart.db}, creating it on start-up,
 * consumes {@code BookDownloaded} events, publishes {@code BookIndexed} events, and reads the
 * ingestion log {@code DATA_DIR/datalake/ingestion.db} read-only, together with the books held by
 * the crawlers registered in Consul, to locate available books for the administrative endpoints.
 * A document that is not on this node is read from a crawler that holds a replica
 * ({@code documents/cluster.md}, section 7.2). It starts even if the broker is down and connects when it is back. The
 * worker identity and {@code CONSUL_URL} of {@code documents/cluster.md} are also read.
 *
 * <p>Design A: the datamart is the index origin {@code <WORKER_ID>:<uuid>}, and its versioned
 * changes are served on {@code GET /index/versions} and {@code GET /index/changes} for the search
 * copies (documents/cluster.md, section 9.1).
 *
 * <p>Design B ({@code INDEX_BACKEND=hazelcast}): the indexer embeds a Hazelcast member configured by
 * the {@code HAZELCAST_*} settings, the index is the distributed one of section 9.2 and there are no
 * Design A routes. The member stops after the consumer, so updates in progress can finish.
 */
public final class IndexerApp {

    /** Name reported by the health endpoint. */
    public static final String SERVICE_NAME = "indexer-service";

    /** File name of the ingestion log inside the datalake (owned by the Crawler Service). */
    public static final String INGESTION_DB = "ingestion.db";

    /** Name of the role in Consul and in {@code WORKER_ROLES}. */
    public static final String ROLE = "indexer";

    private static final Logger LOG = LoggerFactory.getLogger(IndexerApp.class);

    private IndexerApp() {
    }

    /** Starts the service wired from the configuration and stops it when the JVM shuts down. */
    public static void main(String[] args) throws StorageException {
        String brokerUrl = Config.get("BROKER_URL", "tcp://localhost:61616");
        WorkerIdentity identity = WorkerIdentity.fromConfig();
        boolean designB = "hazelcast".equalsIgnoreCase(Config.get("INDEX_BACKEND", "sqlite"));
        HazelcastInstance member = null;
        IndexStore index;
        if (designB) {
            member = Hazelcast.newHazelcastInstance(HazelcastSettings.fromConfig(identity.advertiseHost())
                    .memberConfig().setProperty("hazelcast.shutdownhook.enabled", "false"));
            index = new HazelcastIndexStore(member);
        } else {
            index = new SqliteDatamartStore(Config.datamartDb(), identity.workerId());
        }
        DocumentsClient documents = new DocumentsClient();
        BookIndexer indexer = new BookIndexer(new ReplicatedDocumentReader(new FileSystemDocumentReader(), documents), index);
        BookIndexedPublisher publisher = new BookIndexedPublisher(brokerUrl, identity.workerId());
        ClusterBookSource books = new ClusterBookSource(new IngestionLogReader(Config.datalakeDir().resolve(INGESTION_DB)),
                ConsulCatalog.fromConfig(), documents);
        IndexingService service = new IndexingService(books, indexer, index, publisher);
        BookDownloadedConsumer consumer =
                new BookDownloadedConsumer(brokerUrl, indexer, Config.getInt("INDEXER_WORKERS", 2), identity);

        Javalin app = designB
                ? start(Config.getInt("INDEXER_PORT", 7002), service, identity, readiness(member, consumer))
                : start(Config.getInt("INDEXER_PORT", 7002), service, identity,
                        readiness((SqliteDatamartStore) index, consumer),
                        new IndexSyncRoutes(new SqliteIndexChanges(Config.datamartDb())));
        consumer.start();
        ConsulRegistration consul = ConsulRegistration.fromConfig(ROLE, app.port(), identity).start();
        HazelcastInstance stopLast = member;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            consul.close();
            consumer.close();
            publisher.close();
            app.stop();
            if (stopLast != null) {
                stopLast.shutdown();
            }
        }, "indexer-shutdown"));
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port), always ready. */
    public static Javalin start(int port, IndexingService service) {
        return start(port, service, WorkerIdentity.fromConfig(), Readiness.Check.alwaysReady());
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port), without the Design A routes. */
    public static Javalin start(int port, IndexingService service, WorkerIdentity identity, Readiness.Check readiness) {
        return start(port, service, identity, readiness, null);
    }

    /**
     * Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running.
     *
     * @param indexSync the Design A routes over the datamart, or {@code null} for none
     */
    public static Javalin start(int port, IndexingService service, WorkerIdentity identity, Readiness.Check readiness,
                                IndexSyncRoutes indexSync) {
        Javalin app = Javalin.create(config -> config.http.defaultContentType = "application/json");
        RequestTracing.install(app, identity,
                new RequestTracing.TaskRoute(HandlerType.POST, "/index/update/{book_id}", TaskLog.INDEX));
        app.get("/health", ctx -> ctx.result(HealthEndpoints.health(SERVICE_NAME, identity)));
        app.get("/ready", ctx -> {
            HealthEndpoints.Response response = HealthEndpoints.ready(SERVICE_NAME, identity, readiness.check());
            ctx.status(response.status()).result(response.body());
        });
        new IndexingController(service).register(app);
        if (indexSync != null) {
            indexSync.register(app);
        }
        app.start(port);
        LOG.info("{} listening on port {}", SERVICE_NAME, app.port());
        return app;
    }

    /**
     * Readiness of the indexer in Design A (documents/cluster.md, section 6.2): the datamart answers a
     * query and the consumer is connected to the broker.
     */
    public static Readiness.Check readiness(SqliteDatamartStore index, BookDownloadedConsumer consumer) {
        return Readiness.Check.all(
                () -> {
                    try {
                        index.countBooks();
                        return Readiness.ok();
                    } catch (StorageException e) {
                        return Readiness.notReady("datamart is not open: " + e.getMessage());
                    }
                },
                consuming(consumer));
    }

    /**
     * Readiness of the indexer in Design B (documents/cluster.md, section 6.2): its Hazelcast member is
     * running and the consumer is connected to the broker. It does not query the maps, so a partition
     * migration never makes it unready.
     */
    public static Readiness.Check readiness(HazelcastInstance member, BookDownloadedConsumer consumer) {
        return Readiness.Check.all(
                () -> member.getLifecycleService().isRunning() ? Readiness.ok()
                        : Readiness.notReady("not a running member of the Hazelcast cluster"),
                consuming(consumer));
    }

    private static Readiness.Check consuming(BookDownloadedConsumer consumer) {
        return () -> consumer.isConsuming() ? Readiness.ok() : Readiness.notReady("consumer is not connected to the broker");
    }
}
