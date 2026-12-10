package com.thescratchers.searchengine.crawler.infrastructure.adapters.web;

import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.CrawlerApp;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.DocumentService;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentControllerTest {

    private static final Instant T = Instant.parse("2026-12-10T10:00:00Z");

    @TempDir
    Path tempDir;

    private SqliteIngestionLog log;
    private Javalin app;
    private String location;
    private final DocumentsClient client = new DocumentsClient();
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() throws Exception {
        FileSystemDatalake datalake = new FileSystemDatalake(tempDir.resolve("datalake"), DatalakeLayout.BOOK_BASED);
        log = new SqliteIngestionLog(tempDir.resolve("datalake/ingestion.db"));
        IngestionService ingestion = new IngestionService(new BookDownloader(id -> {
            throw new DownloadException(id, DownloadException.Reason.NOT_FOUND, "none");
        }, datalake, Clock.systemUTC()), log, event -> { });
        app = CrawlerApp.start(0, ingestion, new WorkerIdentity("n1", "n1-w1", "127.0.0.1"),
                Readiness.Check.alwaysReady(), null, new DocumentService(log, datalake));
        location = "127.0.0.1:" + app.port();
    }

    @AfterEach
    void tearDown() {
        app.stop();
    }

    @Test
    void aStoredReplicaIsListedAndReadable() throws Exception {
        client.store(location, 1342, new DocumentsClient.Replica("Title: Pride", "It is a truth", T.toString(),
                List.of("h1:7001", location)));

        assertEquals(List.of(new DocumentsClient.Document(1342, T.toString(), List.of("h1:7001", location))),
                client.list(location));
        assertEquals(List.of("h1:7001", location), client.find(location, 1342).orElseThrow().locations());
        assertEquals("Title: Pride", client.read(location, 1342, DocumentsClient.HEADER));
        assertEquals("It is a truth", client.read(location, 1342, DocumentsClient.BODY));
        IngestionRecord record = log.findById(1342).orElseThrow();
        assertTrue(record.isAvailable());
        assertEquals(T, record.ingestedAt());
    }

    @Test
    void aBookLargerThanTheDefaultRequestLimitIsAccepted() throws Exception {
        String body = "word ".repeat(1_000_000);

        client.store(location, 2701, new DocumentsClient.Replica("Title: Moby Dick", body, T.toString(), null));

        assertEquals(body, client.read(location, 2701, DocumentsClient.BODY));
    }

    @Test
    void aBookNotHeldHereIsNotFound() throws Exception {
        log.recordFailed(5, T);

        assertTrue(client.find(location, 5).isEmpty());
        assertTrue(client.find(location, 999).isEmpty());
        assertEquals(404, get("/documents/999/body"));
        assertTrue(client.list(location).isEmpty());
    }

    @Test
    void aReplicaWithoutItsDocumentsOrWithAnInvalidIdIsRejected() throws Exception {
        assertEquals(400, put("/documents/1342", "{\"header\":\"h\",\"ingested_at\":\"2026-12-10T10:00:00Z\"}"));
        assertEquals(400, put("/documents/1342", "{\"header\":\"h\",\"body\":\"b\",\"ingested_at\":\"yesterday\"}"));
        assertEquals(400, put("/documents/1342", "not json"));
        assertEquals(400, put("/documents/0", "{}"));
        assertEquals(400, get("/documents/abc"));
        assertTrue(log.findById(1342).isEmpty());
    }

    private int get(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create("http://" + location + path)).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private int put(String path, String json) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(URI.create("http://" + location + path))
                .PUT(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
