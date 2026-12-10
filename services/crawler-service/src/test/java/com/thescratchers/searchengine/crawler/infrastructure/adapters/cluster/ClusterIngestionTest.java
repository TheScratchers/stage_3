package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.CrawlerApp;
import com.thescratchers.searchengine.crawler.SampleBooks;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import com.thescratchers.searchengine.crawler.architecture.model.IngestResult;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ingestion on several nodes with replication and the shared ingestion log (cluster.md, section 7.2). */
class ClusterIngestionTest {

    @TempDir
    Path tempDir;

    private FakeConsul consul;
    private CrawlerNode n2;
    private final List<BookDownloadedEvent> announced = new ArrayList<>();
    private final AtomicInteger downloads = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        consul = new FakeConsul();
        n2 = new CrawlerNode(tempDir.resolve("n2"), "n2", "n2-w1");
    }

    @AfterEach
    void tearDown() {
        n2.close();
        consul.close();
    }

    /** Ingestion of a crawler on {@code node} that replicates to 2 nodes over the fake cluster. */
    private IngestionService ingestionOn(String node) throws Exception {
        String pride = SampleBooks.rawText(1342);
        Path dir = tempDir.resolve(node);
        BookDownloader downloader = new BookDownloader(id -> {
            downloads.incrementAndGet();
            return pride;
        }, new FileSystemDatalake(dir.resolve("datalake"), DatalakeLayout.BOOK_BASED), Clock.systemUTC());
        SqliteIngestionLog local = new SqliteIngestionLog(dir.resolve("datalake/ingestion.db"));
        WorkerIdentity identity = new WorkerIdentity(node, node + "-w1", "127.0.0.1");
        DocumentsClient client = new DocumentsClient();
        return new IngestionService(downloader,
                new ClusterIngestionLog(local, consul.catalog(), client, identity.workerId()), announced::add,
                new HttpDocumentReplicas(consul.catalog(), client, identity, node + ":7001", 2));
    }

    @Test
    void aBookStoredOnTwoNodesIsNotDownloadedAgainByAThirdOne() throws Exception {
        consul.crawlers(n2.instance());
        IngestionService n1 = ingestionOn("n1");
        IngestionService n3 = ingestionOn("n3");

        IngestResult first = n1.ingest(1342, "task-1");
        IngestResult second = n3.ingest(1342, "task-2");

        assertEquals(IngestResult.STATUS_DOWNLOADED, first.status());
        assertEquals(IngestResult.STATUS_ALREADY_AVAILABLE, second.status());
        assertEquals(1, downloads.get());
        assertEquals(List.of("n1:7001", n2.location()), announced.get(0).locations());
        assertEquals(List.of("n1:7001", n2.location()), announced.get(1).locations());
        assertTrue(n2.log.findById(1342).orElseThrow().isAvailable());
        assertEquals(List.of(1342), n3.listAvailable());
    }

    @Test
    void ingestAnswers503WhenNoOtherNodeCanHoldTheBook() throws Exception {
        Javalin app = CrawlerApp.start(0, ingestionOn("n1"), new WorkerIdentity("n1", "n1-w1", "127.0.0.1"),
                Readiness.Check.alwaysReady());
        try {
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.port() + "/ingest/1342"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(503, response.statusCode());
            assertTrue(response.body().contains("UNAVAILABLE"), response.body());
            assertTrue(announced.isEmpty());
        } finally {
            app.stop();
        }
    }
}
