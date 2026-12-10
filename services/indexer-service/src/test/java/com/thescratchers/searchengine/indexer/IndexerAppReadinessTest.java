package com.thescratchers.searchengine.indexer;

import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.indexer.architecture.operations.BookIndexer;
import com.thescratchers.searchengine.indexer.architecture.operations.IndexingService;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexListener;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.broker.BookDownloadedConsumer;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.FileSystemDocumentReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.IngestionLogReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart.SqliteDatamartStore;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexerAppReadinessTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "127.0.0.1");

    @TempDir
    Path tempDir;

    private Javalin app;
    private BookDownloadedConsumer consumer;
    private IndexingService service;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
        if (consumer != null) {
            consumer.close();
        }
    }

    private void startWithBroker(String brokerUrl) throws Exception {
        SqliteDatamartStore store = new SqliteDatamartStore(tempDir.resolve("datamart.db"));
        BookIndexer indexer = new BookIndexer(new FileSystemDocumentReader(), store);
        service = new IndexingService(new IngestionLogReader(tempDir.resolve("ingestion.db")),
                indexer, store, IndexListener.NONE);
        consumer = new BookDownloadedConsumer(brokerUrl, indexer, 1);
        consumer.start();
        app = IndexerApp.start(0, service, IDENTITY, IndexerApp.readiness(store, consumer));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void readyOnceTheConsumerIsConnected() throws Exception {
        startWithBroker("vm://indexer-ready?broker.persistent=false&broker.useJmx=false");

        HttpResponse<String> response = get("/ready");
        for (int i = 0; i < 50 && response.statusCode() != 200; i++) {
            Thread.sleep(100);
            response = get("/ready");
        }

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"worker_id\":\"n2-w1\""));
    }

    @Test
    void notReadyWhileTheBrokerIsUnreachable() throws Exception {
        startWithBroker("tcp://localhost:1");

        HttpResponse<String> response = get("/ready");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("consumer is not connected to the broker"), response.body());
        assertEquals(200, get("/health").statusCode());
    }

    @Test
    void designBIsReadyOnlyWhileItsHazelcastMemberRuns() throws Exception {
        HazelcastInstance member = Hazelcast.newHazelcastInstance(new HazelcastSettings(List.of(), freePort(), 1,
                "test-" + UUID.randomUUID(), "127.0.0.1", false).memberConfig());
        startWithBroker("vm://indexer-ready-b?broker.persistent=false&broker.useJmx=false");
        app.stop();
        app = IndexerApp.start(0, service, IDENTITY, IndexerApp.readiness(member, consumer));
        HttpResponse<String> response = get("/ready");
        for (int i = 0; i < 50 && response.statusCode() != 200; i++) {
            Thread.sleep(100);
            response = get("/ready");
        }
        assertEquals(200, response.statusCode(), response.body());

        member.getLifecycleService().terminate();

        response = get("/ready");
        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("not a running member of the Hazelcast cluster"), response.body());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
