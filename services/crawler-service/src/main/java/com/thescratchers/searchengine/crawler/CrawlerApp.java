package com.thescratchers.searchengine.crawler;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.ConsulRegistration;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.HealthEndpoints;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.RequestTracing;
import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.CrawlScheduler;
import com.thescratchers.searchengine.crawler.architecture.operations.DocumentService;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqBookDownloadedPublisher;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqCrawlQueue;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.BrokerConnectionMonitor;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.CrawlRequestConsumer;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster.ClusterIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster.HttpDocumentReplicas;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg.GutenbergHttpClient;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.web.DocumentController;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.web.IngestionController;
import io.javalin.Javalin;
import io.javalin.http.HandlerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.function.BooleanSupplier;

/**
 * Entry point and composition root of the Crawler Service: the only class that knows which adapter
 * implements each port.
 *
 * <p>Configuration: {@code CRAWLER_PORT} (default 7001), {@code DATA_DIR}, {@code BROKER_URL},
 * {@code GUTENBERG_BASE_URL}, {@code GUTENBERG_TIMEOUT_SECONDS}, {@code DATALAKE_LAYOUT},
 * {@code CRAWLER_WORKERS} (threads taking books from the crawl work queue, default 1) and
 * {@code DATALAKE_REPLICAS} (nodes that must hold a book before it is announced, default 1), plus
 * the worker identity and {@code CONSUL_URL} of {@code documents/cluster.md}. The HTTP API is
 * specified in {@code documents/openapi.yaml}.
 */
public final class CrawlerApp {

    /** Name reported by the health endpoint. */
    public static final String SERVICE_NAME = "crawler-service";

    /** Name of the role in Consul and in {@code WORKER_ROLES}. */
    public static final String ROLE = "crawler";

    private static final Logger LOG = LoggerFactory.getLogger(CrawlerApp.class);

    /** Largest request body accepted: a replica of a book ({@code PUT /documents/{book_id}}). */
    private static final long MAX_REQUEST_BYTES = 64L * 1024 * 1024;

    private CrawlerApp() {
    }

    /** Starts the service wired from the configuration; exits with status 1 if it cannot start. */
    public static void main(String[] args) {
        try {
            WorkerIdentity identity = WorkerIdentity.fromConfig();
            Path datalake = Config.datalakeDir();
            int port = Config.getInt("CRAWLER_PORT", 7001);
            SqliteIngestionLog log = new SqliteIngestionLog(datalake.resolve(SqliteIngestionLog.FILE_NAME));
            String brokerUrl = Config.get("BROKER_URL", "tcp://localhost:61616");
            BrokerConnectionMonitor broker = new BrokerConnectionMonitor(brokerUrl).start();
            FileSystemDatalake files = FileSystemDatalake.fromConfig();
            IngestionService service = createService(log, files, identity, port);
            CrawlRequestConsumer consumer =
                    new CrawlRequestConsumer(brokerUrl, service, Config.getInt("CRAWLER_WORKERS", 1), identity);

            Javalin app = start(port, service, identity, readiness(datalake, log, broker, consumer::isConsuming),
                    new CrawlScheduler(ActiveMqCrawlQueue.fromConfig()), new DocumentService(log, files));
            consumer.start();
            ConsulRegistration consul = ConsulRegistration.fromConfig(ROLE, app.port(), identity).start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                consul.close();
                app.stop();
                consumer.close();
                broker.close();
            }, "crawler-shutdown"));
        } catch (StorageException | RuntimeException e) {
            LOG.error("Fatal error starting {}", SERVICE_NAME, e);
            System.exit(1);
        }
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port), always ready. */
    public static Javalin start(int port, IngestionService service) {
        return start(port, service, WorkerIdentity.fromConfig(), Readiness.Check.alwaysReady(), null);
    }

    /** Same as {@link #start(int, IngestionService)}, also serving {@code POST /crawl/{book_id}}. */
    public static Javalin start(int port, IngestionService service, CrawlScheduler scheduler) {
        return start(port, service, WorkerIdentity.fromConfig(), Readiness.Check.alwaysReady(), scheduler);
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running. */
    public static Javalin start(int port, IngestionService service, WorkerIdentity identity, Readiness.Check readiness) {
        return start(port, service, identity, readiness, null);
    }

    /**
     * Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running;
     * {@code POST /crawl/{book_id}} is served when {@code scheduler} is not {@code null}.
     */
    public static Javalin start(int port, IngestionService service, WorkerIdentity identity, Readiness.Check readiness,
                                CrawlScheduler scheduler) {
        return start(port, service, identity, readiness, scheduler, null);
    }

    /**
     * Same as {@link #start(int, IngestionService, WorkerIdentity, Readiness.Check, CrawlScheduler)},
     * also serving the internal {@code /documents} routes when {@code documents} is not {@code null}.
     */
    public static Javalin start(int port, IngestionService service, WorkerIdentity identity, Readiness.Check readiness,
                                CrawlScheduler scheduler, DocumentService documents) {
        Javalin app = Javalin.create(config -> {
            config.http.defaultContentType = "application/json";
            config.http.maxRequestSize = MAX_REQUEST_BYTES;
        });
        RequestTracing.install(app, identity,
                new RequestTracing.TaskRoute(HandlerType.POST, "/ingest/{book_id}", TaskLog.INGEST));
        app.get("/health", ctx -> ctx.result(HealthEndpoints.health(SERVICE_NAME, identity)));
        app.get("/ready", ctx -> {
            HealthEndpoints.Response response = HealthEndpoints.ready(SERVICE_NAME, identity, readiness.check());
            ctx.status(response.status()).result(response.body());
        });
        new IngestionController(service, scheduler).register(app);
        if (documents != null) {
            new DocumentController(documents).register(app);
        }
        app.start(port);
        LOG.info("{} listening on port {}", SERVICE_NAME, app.port());
        return app;
    }

    /**
     * Readiness of the crawler (documents/cluster.md, section 6.2): the datalake directory is
     * writable, the ingestion log answers a query, the broker connection is open and every worker of
     * the crawl queue consumer is taking requests.
     */
    public static Readiness.Check readiness(Path datalake, SqliteIngestionLog log, BrokerConnectionMonitor broker,
                                            BooleanSupplier crawlConsumer) {
        return Readiness.Check.all(
                () -> datalakeWritable(datalake),
                () -> {
                    try {
                        log.findById(0);
                        return Readiness.ok();
                    } catch (StorageException e) {
                        return Readiness.notReady("ingestion log is not reachable: " + e.getMessage());
                    }
                },
                () -> broker.isConnected() ? Readiness.ok() : Readiness.notReady("broker connection is not open"),
                () -> crawlConsumer.getAsBoolean() ? Readiness.ok()
                        : Readiness.notReady("crawl queue consumer is not consuming"));
    }

    private static Readiness datalakeWritable(Path datalake) {
        try {
            Files.createDirectories(datalake);
        } catch (IOException e) {
            return Readiness.notReady("datalake directory cannot be created: " + datalake);
        }
        return Files.isWritable(datalake) ? Readiness.ok() : Readiness.notReady("datalake directory is not writable: " + datalake);
    }

    /**
     * Ingestion over the shared view of the ingestion log, replicating every book to
     * {@code DATALAKE_REPLICAS} nodes (documents/cluster.md, section 7.2).
     */
    private static IngestionService createService(SqliteIngestionLog log, FileSystemDatalake files,
                                                  WorkerIdentity identity, int port) {
        BookDownloader downloader = new BookDownloader(GutenbergHttpClient.fromConfig(), files, Clock.systemUTC());
        ConsulCatalog catalog = ConsulCatalog.fromConfig();
        DocumentsClient client = new DocumentsClient();
        HttpDocumentReplicas replicas = new HttpDocumentReplicas(catalog, client, identity,
                identity.advertiseHost() + ":" + port, Config.getInt(HttpDocumentReplicas.REPLICAS_KEY, 1));
        return new IngestionService(downloader, new ClusterIngestionLog(log, catalog, client, identity.workerId()),
                ActiveMqBookDownloadedPublisher.fromConfig(), replicas);
    }
}
