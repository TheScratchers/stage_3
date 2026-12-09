package com.thescratchers.searchengine.search;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.common.infrastructure.ConsulRegistration;
import com.thescratchers.searchengine.common.infrastructure.HealthEndpoints;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.RequestTracing;
import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.operations.FilterValuesCache;
import com.thescratchers.searchengine.search.architecture.operations.SearchService;
import com.thescratchers.searchengine.search.architecture.ports.IndexReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.broker.BookIndexedSubscriber;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteDatamartReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.web.SearchController;
import io.javalin.Javalin;
import io.javalin.http.HandlerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point and composition root of the Search Engine Service: the front-end API over the
 * index written by the Indexer Service. The only class that knows which adapter implements each
 * port.
 *
 * <p>Configuration: {@code SEARCH_PORT} (default 7003), {@code DATA_DIR} (the datamart is
 * {@code DATA_DIR/datamarts/datamart.db}, opened read-only) and {@code BROKER_URL} (subscription to
 * {@code BookIndexed} events). The service starts and answers requests even if the datamart or
 * the broker are not available yet; {@code GET /ready} tells whether it can answer searches. The
 * worker identity and {@code CONSUL_URL} of {@code documents/cluster.md} are also read.
 * {@code TASK_LOG_SEARCH=false} turns off the {@code task=search} log line (headers stay).
 */
public final class SearchApp {

    /** Name reported by the health endpoint. */
    public static final String SERVICE_NAME = "search-engine-service";

    /** Name of the role in Consul and in {@code WORKER_ROLES}. */
    public static final String ROLE = "search";

    private static final Logger LOG = LoggerFactory.getLogger(SearchApp.class);

    private SearchApp() {
    }

    /** Starts the service wired from the configuration and stops it when the JVM shuts down. */
    public static void main(String[] args) {
        SqliteDatamartReader reader = new SqliteDatamartReader(Config.datamartDb());
        FilterValuesCache filterValues = new FilterValuesCache(reader);
        BookIndexedSubscriber subscriber =
                new BookIndexedSubscriber(Config.get("BROKER_URL", "tcp://localhost:61616"), filterValues);

        WorkerIdentity identity = WorkerIdentity.fromConfig();
        Javalin app = start(Config.getInt("SEARCH_PORT", 7003), reader, filterValues, identity, readiness(reader));
        subscriber.start();
        ConsulRegistration consul = ConsulRegistration.fromConfig(ROLE, app.port(), identity).start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            consul.close();
            subscriber.close();
            app.stop();
        }, "search-shutdown"));
    }

    /**
     * Starts the HTTP server on {@code port} ({@code 0} picks a free port) over the datamart of
     * {@code DATA_DIR}, without subscribing to index events, and returns it running.
     */
    public static Javalin start(int port) {
        SqliteDatamartReader reader = new SqliteDatamartReader(Config.datamartDb());
        return start(port, reader, new FilterValuesCache(reader));
    }

    /** Starts the HTTP server on {@code port} over the given index and filter cache. */
    public static Javalin start(int port, IndexReader reader, FilterValuesCache filterValues) {
        return start(port, reader, filterValues, WorkerIdentity.fromConfig(), Readiness.Check.alwaysReady());
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running. */
    public static Javalin start(int port, IndexReader reader, FilterValuesCache filterValues,
                                WorkerIdentity identity, Readiness.Check readiness) {
        Javalin app = Javalin.create(config -> {
            config.http.defaultContentType = "application/json";
            // Browser front-ends may be served from another origin (see documents/openapi.yaml).
            config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> rule.anyHost()));
        });
        if (Config.getBoolean("TASK_LOG_SEARCH", true)) {
            RequestTracing.install(app, identity, new RequestTracing.TaskRoute(HandlerType.GET, "/search", TaskLog.SEARCH));
        } else {
            // Benchmarks: keep the tracing headers, drop the one log line per search.
            RequestTracing.install(app, identity);
        }
        app.get("/health", ctx -> ctx.result(HealthEndpoints.health(SERVICE_NAME, identity)));
        app.get("/ready", ctx -> {
            HealthEndpoints.Response response = HealthEndpoints.ready(SERVICE_NAME, identity, readiness.check());
            ctx.status(response.status()).result(response.body());
        });
        new SearchController(new SearchService(reader, filterValues)).register(app);
        app.start(port);
        LOG.info("{} listening on port {}", SERVICE_NAME, app.port());
        return app;
    }

    /**
     * Readiness of a Design A search instance (documents/cluster.md, section 6.2): its local index
     * is present and can be read. The version condition of the local copy is added by A4.
     */
    public static Readiness.Check readiness(IndexReader reader) {
        return () -> {
            try {
                reader.findBook(0);
                return Readiness.ok();
            } catch (IndexUnavailableException e) {
                return Readiness.notReady("local index is not available yet");
            } catch (StorageException e) {
                return Readiness.notReady("local index cannot be read: " + e.getMessage());
            }
        };
    }
}
