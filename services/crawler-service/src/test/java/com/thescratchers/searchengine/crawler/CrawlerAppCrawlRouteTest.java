package com.thescratchers.searchengine.crawler;

import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.CrawlScheduler;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.broker.ActiveMqCrawlQueue;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg.GutenbergHttpClient;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code POST /crawl/{book_id}} puts the book in the crawl work queue and answers at once; ingest
 * requests carry their request id to the {@code BookDownloaded} event.
 */
class CrawlerAppCrawlRouteTest {

    @TempDir
    Path tempDir;

    private final List<CrawlRequest> queued = new ArrayList<>();
    private final List<BookDownloadedEvent> announced = new ArrayList<>();
    private boolean brokerDown;
    private Javalin app;

    @BeforeEach
    void setUp() throws Exception {
        BookDownloader downloader = new BookDownloader(new GutenbergHttpClient("http://localhost:1", Duration.ofSeconds(1)),
                new FileSystemDatalake(tempDir, DatalakeLayout.TIME_BASED), Clock.systemUTC());
        SqliteIngestionLog log = new SqliteIngestionLog(tempDir.resolve("ingestion.db"));
        log.recordAvailable(1342, "/dl/1342.header.txt", "/dl/1342.body.txt", Instant.parse("2026-12-01T10:00:00Z"));
        IngestionService service = new IngestionService(downloader, log, announced::add);
        CrawlScheduler scheduler = new CrawlScheduler(request -> {
            if (brokerDown) {
                throw new EventPublicationException("broker down", null);
            }
            queued.add(request);
        });
        app = CrawlerApp.start(0, service, new WorkerIdentity("n1", "n1-w1", "10.0.0.1"),
                Readiness.Check.alwaysReady(), scheduler);
    }

    @AfterEach
    void tearDown() {
        app.stop();
    }

    @Test
    void queuesTheBookAndReturnsItsTaskId() throws Exception {
        HttpResponse<String> response = post("/crawl/1342");

        assertEquals(202, response.statusCode());
        assertEquals(1, queued.size());
        assertEquals(1342, queued.get(0).bookId());
        assertTrue(response.body().contains("\"task_id\":\"" + queued.get(0).taskId() + "\""));
        assertTrue(response.body().contains("\"status\":\"queued\""));
    }

    @Test
    void rejectsAnInvalidBookId() throws Exception {
        assertEquals(400, post("/crawl/0").statusCode());
        assertEquals(400, post("/crawl/abc").statusCode());
        assertTrue(queued.isEmpty());
    }

    @Test
    void answers503WhenTheQueueIsUnavailable() throws Exception {
        brokerDown = true;

        HttpResponse<String> response = post("/crawl/1342");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("UNAVAILABLE"));
    }

    @Test
    void withTheClusterFailoverUrlAndNoBrokerItAnswers503WithinSeconds() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String cluster = "failover:(tcp://127.0.0.1:" + closedPort + ")?randomize=false&priorityBackup=true";
        IngestionService service = new IngestionService(new BookDownloader(
                new GutenbergHttpClient("http://localhost:1", Duration.ofSeconds(1)),
                new FileSystemDatalake(tempDir.resolve("real"), DatalakeLayout.TIME_BASED), Clock.systemUTC()),
                new SqliteIngestionLog(tempDir.resolve("real.db")), event -> { });
        try (ActiveMqCrawlQueue queue = ActiveMqCrawlQueue.forBrokerUrl(cluster)) {
            Javalin real = CrawlerApp.start(0, service, new CrawlScheduler(queue));
            try {
                long start = System.nanoTime();
                HttpResponse<String> response = post(real, "/crawl/1342");
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;

                assertEquals(503, response.statusCode());
                assertTrue(elapsedMs < 10_000, "answered after " + elapsedMs + " ms");
            } finally {
                real.stop();
            }
        }
    }

    @Test
    void anIngestRequestPassesItsRequestIdToBookDownloaded() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/ingest/1342"))
                .header("X-Request-Id", "req-7").POST(HttpRequest.BodyPublishers.noBody()).build();

        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertEquals("req-7", response.headers().firstValue("X-Request-Id").orElseThrow());
        assertEquals("n1-w1", response.headers().firstValue("X-Worker-Id").orElseThrow());
        assertEquals("req-7", announced.get(0).taskId());
    }

    private HttpResponse<String> post(String path) throws Exception {
        return post(app, path);
    }

    private static HttpResponse<String> post(Javalin target, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.port() + path))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }
}
