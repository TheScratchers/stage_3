package com.thescratchers.searchengine.indexer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.architecture.operations.BookIndexer;
import com.thescratchers.searchengine.indexer.architecture.operations.IndexingService;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexListener;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.FileSystemDocumentReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.IngestionLogReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart.SqliteDatamartStore;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The indexer serves the Design A change feed of its own datamart (documents/cluster.md, section 9.1). */
class IndexerAppIndexSyncTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "127.0.0.1");

    @TempDir
    Path tempDir;

    private Javalin app;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
    }

    @Test
    void servesTheVersionsAndChangesOfItsDatamart() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(db, IDENTITY.workerId());
        IndexingService service = new IndexingService(new IngestionLogReader(tempDir.resolve("ingestion.db")),
                new BookIndexer(new FileSystemDocumentReader(), store), store, IndexListener.NONE);
        app = IndexerApp.start(0, service, IDENTITY, Readiness.Check.alwaysReady(),
                new IndexSyncRoutes(new SqliteIndexChanges(db)));
        store.indexBook(new BookRecord(1342, "Pride and Prejudice", "Jane Austen", "en", 1998), Map.of("pride", 50));

        JsonObject versions = json(get("/index/versions"));
        JsonObject changes = json(get("/index/changes?origin=" + URLEncoder.encode(store.origin(), StandardCharsets.UTF_8)));

        assertEquals(1, versions.getAsJsonObject("versions").get(store.origin()).getAsLong());
        assertEquals(1, changes.get("up_to").getAsLong());
        assertEquals(1342, changes.getAsJsonArray("changes").get(0).getAsJsonObject()
                .getAsJsonObject("book").get("book_id").getAsInt());
    }

    @Test
    void withoutTheRoutesTheFeedIsNotServed() throws Exception {
        SqliteDatamartStore store = new SqliteDatamartStore(tempDir.resolve("datamart.db"));
        IndexingService service = new IndexingService(new IngestionLogReader(tempDir.resolve("ingestion.db")),
                new BookIndexer(new FileSystemDocumentReader(), store), store, IndexListener.NONE);
        app = IndexerApp.start(0, service, IDENTITY, Readiness.Check.alwaysReady());

        assertEquals(404, get("/index/versions").statusCode());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
