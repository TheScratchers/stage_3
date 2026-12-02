package com.thescratchers.searchengine.crawler;

import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqBookDownloadedPublisher;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrawlerAppHealthTest {

    @TempDir
    Path tempDir;

    private Javalin app;
    private ActiveMqBookDownloadedPublisher publisher;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
        if (publisher != null) {
            publisher.close();
        }
    }

    @Test
    void healthEndpointReportsUp() throws Exception {
        GutenbergHttpClient client = new GutenbergHttpClient("http://localhost:1", Duration.ofSeconds(1));
        FileSystemDatalake writer = new FileSystemDatalake(tempDir.resolve("datalake"), DatalakeLayout.TIME_BASED);
        BookDownloader downloader = new BookDownloader(client, writer, Clock.systemUTC());
        SqliteIngestionLog store = new SqliteIngestionLog(tempDir.resolve("datalake/ingestion.db"));

        ActiveMQConnectionFactory brokerFactory = new ActiveMQConnectionFactory("vm://localhost?broker.persistent=false");
        publisher = new ActiveMqBookDownloadedPublisher(brokerFactory);
        IngestionService service = new IngestionService(downloader, store, publisher);

        app = CrawlerApp.start(0, service);
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertTrue(response.body().contains("\"service\":\"crawler-service\""));
        assertTrue(response.body().contains("\"status\":\"UP\""));
    }
}

