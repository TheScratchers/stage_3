package com.thescratchers.searchengine.crawler;

import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqBookDownloadedPublisher;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.BrokerConnectionMonitor;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg.GutenbergHttpClient;
import io.javalin.Javalin;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrawlerAppReadinessTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n1", "n1-w1", "127.0.0.1");

    @TempDir
    Path tempDir;

    private Javalin app;
    private BrokerConnectionMonitor monitor;
    private ActiveMqBookDownloadedPublisher publisher;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
        if (monitor != null) {
            monitor.close();
        }
        if (publisher != null) {
            publisher.close();
        }
    }

    private void startWithBroker(String brokerUrl) throws Exception {
        startWithBroker(brokerUrl, () -> true);
    }

    private void startWithBroker(String brokerUrl, BooleanSupplier crawlConsumer) throws Exception {
        Path datalake = tempDir.resolve("datalake");
        SqliteIngestionLog log = new SqliteIngestionLog(datalake.resolve(SqliteIngestionLog.FILE_NAME));
        BookDownloader downloader = new BookDownloader(
                new GutenbergHttpClient("http://localhost:1", Duration.ofSeconds(1)),
                new FileSystemDatalake(datalake, DatalakeLayout.TIME_BASED), Clock.systemUTC());
        publisher = new ActiveMqBookDownloadedPublisher(new ActiveMQConnectionFactory(brokerUrl));
        monitor = new BrokerConnectionMonitor(brokerUrl).start();
        app = CrawlerApp.start(0, new IngestionService(downloader, log, publisher), IDENTITY,
                CrawlerApp.readiness(datalake, log, monitor, crawlConsumer));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void healthReportsTheWorkerAndNode() throws Exception {
        startWithBroker("vm://crawler-health?broker.persistent=false&broker.useJmx=false");

        HttpResponse<String> response = get("/health");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"status\":\"UP\""));
        assertTrue(response.body().contains("\"worker_id\":\"n1-w1\""));
        assertTrue(response.body().contains("\"node\":\"n1\""));
    }

    @Test
    void readyOnceTheBrokerConnectionIsOpen() throws Exception {
        startWithBroker("vm://crawler-ready?broker.persistent=false&broker.useJmx=false");

        HttpResponse<String> response = get("/ready");
        for (int i = 0; i < 50 && response.statusCode() != 200; i++) {
            Thread.sleep(100);
            response = get("/ready");
        }

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"ready\":true"));
    }

    @Test
    void notReadyWhileTheBrokerIsUnreachable() throws Exception {
        startWithBroker("tcp://localhost:1");

        HttpResponse<String> response = get("/ready");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("\"ready\":false"));
        assertTrue(response.body().contains("broker connection is not open"), response.body());
        // Liveness is independent of readiness.
        assertEquals(200, get("/health").statusCode());
    }

    @Test
    void notReadyWhileTheCrawlConsumerIsNotConsuming() throws Exception {
        startWithBroker("vm://crawler-idle?broker.persistent=false&broker.useJmx=false", () -> false);

        HttpResponse<String> response = get("/ready");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("crawl queue consumer is not consuming"), response.body());
    }
}
