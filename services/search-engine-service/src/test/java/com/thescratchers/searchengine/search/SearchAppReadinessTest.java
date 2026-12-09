package com.thescratchers.searchengine.search;

import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.search.architecture.operations.FilterValuesCache;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteDatamartReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.TestDatamart;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchAppReadinessTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n3", "n3-w1", "127.0.0.1");

    @TempDir
    Path tempDir;

    private Javalin app;

    @AfterEach
    void stop() {
        if (app != null) {
            app.stop();
        }
    }

    private void start(Path datamart) {
        SqliteDatamartReader reader = new SqliteDatamartReader(datamart);
        app = SearchApp.start(0, reader, new FilterValuesCache(reader), IDENTITY, SearchApp.readiness(reader));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void notReadyWhileTheLocalIndexDoesNotExist() throws Exception {
        start(tempDir.resolve("missing/datamart.db"));

        HttpResponse<String> response = get("/ready");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("local index is not available yet"), response.body());
        assertTrue(response.body().contains("\"node\":\"n3\""));
        assertEquals(200, get("/health").statusCode());
    }

    @Test
    void notReadyWhileTheIndexHasNoSchemaYet() throws Exception {
        Path datamart = tempDir.resolve("empty.db");
        java.nio.file.Files.createFile(datamart);
        start(datamart);

        assertEquals(503, get("/ready").statusCode());
    }

    @Test
    void readyWhenTheLocalIndexCanBeRead() throws Exception {
        start(TestDatamart.create(tempDir.resolve("datamart.db")));

        HttpResponse<String> response = get("/ready");

        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"ready\":true"));
    }
}
