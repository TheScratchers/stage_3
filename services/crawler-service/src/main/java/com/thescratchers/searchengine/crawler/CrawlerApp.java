package com.thescratchers.searchengine.crawler;

import com.google.gson.Gson;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqBookDownloadedPublisher;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg.GutenbergHttpClient;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.web.IngestionController;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.Map;

/**
 * Entry point and composition root of the Crawler Service: the only class that knows which adapter
 * implements each port.
 *
 * <p>Configuration: {@code CRAWLER_PORT} (default 7001), {@code DATA_DIR}, {@code BROKER_URL},
 * {@code GUTENBERG_BASE_URL}, {@code GUTENBERG_TIMEOUT_SECONDS} and {@code DATALAKE_LAYOUT}. The
 * HTTP API is specified in {@code documents/openapi.yaml}.
 */
public final class CrawlerApp {

    /** Name reported by the health endpoint. */
    public static final String SERVICE_NAME = "crawler-service";

    private static final Logger LOG = LoggerFactory.getLogger(CrawlerApp.class);
    private static final Gson GSON = new Gson();

    private CrawlerApp() {
    }

    /** Starts the service wired from the configuration; exits with status 1 if it cannot start. */
    public static void main(String[] args) {
        try {
            start(Config.getInt("CRAWLER_PORT", 7001), createService());
        } catch (StorageException | RuntimeException e) {
            LOG.error("Fatal error starting {}", SERVICE_NAME, e);
            System.exit(1);
        }
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running. */
    public static Javalin start(int port, IngestionService service) {
        Javalin app = Javalin.create(config -> config.http.defaultContentType = "application/json");
        app.get("/health", ctx -> ctx.result(GSON.toJson(Map.of("service", SERVICE_NAME, "status", "UP"))));
        new IngestionController(service).register(app);
        app.start(port);
        LOG.info("{} listening on port {}", SERVICE_NAME, app.port());
        return app;
    }

    private static IngestionService createService() throws StorageException {
        BookDownloader downloader = new BookDownloader(GutenbergHttpClient.fromConfig(),
                FileSystemDatalake.fromConfig(), Clock.systemUTC());
        SqliteIngestionLog log = new SqliteIngestionLog(Config.datalakeDir().resolve(SqliteIngestionLog.FILE_NAME));
        return new IngestionService(downloader, log, ActiveMqBookDownloadedPublisher.fromConfig());
    }
}
