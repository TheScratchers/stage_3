package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexSyncRoutesTest {

    private static final String ORIGIN = "n1-w1:3f2a";
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    Path tempDir;

    private Path db;
    private Javalin app;

    @BeforeEach
    void setUp() throws SQLException {
        db = tempDir.resolve("datamart.db");
        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE books (book_id INTEGER PRIMARY KEY, title TEXT NOT NULL, author TEXT, "
                    + "language TEXT, year INTEGER, indexed_at TEXT NOT NULL)");
            stmt.execute("CREATE TABLE postings (term TEXT NOT NULL, book_id INTEGER NOT NULL, "
                    + "frequency INTEGER NOT NULL, PRIMARY KEY (term, book_id))");
            SqliteIndexChanges.createSchema(conn);
            stmt.execute("INSERT INTO books VALUES (1342, 'Pride and Prejudice', 'Jane Austen', 'en', 1998, "
                    + "'2026-12-15T17:30:00Z')");
            stmt.execute("INSERT INTO postings VALUES ('pride', 1342, 50), ('prejudice', 1342, 8)");
            SqliteIndexChanges.putChange(conn, ORIGIN, 41, ChangeType.UPSERT, 1342, "2026-12-15T17:30:00Z");
            SqliteIndexChanges.putChange(conn, ORIGIN, 42, ChangeType.DELETE, 84, "2026-12-15T17:31:00Z");
            SqliteIndexChanges.advanceOrigin(conn, ORIGIN, 42);
        }
        app = Javalin.create();
        new IndexSyncRoutes(new SqliteIndexChanges(db)).register(app);
        app.start(0);
    }

    @AfterEach
    void tearDown() {
        app.stop();
    }

    @Test
    void versionsListsEveryOrigin() throws Exception {
        HttpResponse<String> response = get("/index/versions");

        assertEquals(200, response.statusCode());
        assertEquals("{\"versions\":{\"" + ORIGIN + "\":42}}", response.body());
    }

    @Test
    void changesFollowTheContractFormat() throws Exception {
        HttpResponse<String> response = get("/index/changes?origin=" + encode(ORIGIN) + "&after=0");

        assertEquals(200, response.statusCode());
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(ORIGIN, body.get("origin").getAsString());
        assertEquals(42, body.get("up_to").getAsLong());
        JsonObject upsert = body.getAsJsonArray("changes").get(0).getAsJsonObject();
        assertEquals(41, upsert.get("index_version").getAsLong());
        assertEquals("upsert", upsert.get("type").getAsString());
        assertEquals("2026-12-15T17:30:00Z", upsert.get("indexed_at").getAsString());
        assertEquals(1342, upsert.getAsJsonObject("book").get("book_id").getAsInt());
        assertEquals("Jane Austen", upsert.getAsJsonObject("book").get("author").getAsString());
        assertEquals(50, upsert.getAsJsonObject("postings").get("pride").getAsInt());
        JsonObject delete = body.getAsJsonArray("changes").get(1).getAsJsonObject();
        assertEquals("delete", delete.get("type").getAsString());
        assertEquals("{\"book_id\":84}", delete.get("book").toString());
        assertFalse(delete.has("postings"));
    }

    @Test
    void aPageReadsBackIntoTheSameChanges() throws Exception {
        String body = get("/index/changes?origin=" + encode(ORIGIN) + "&after=40&limit=5").body();

        ChangePage page = IndexSyncRoutes.GSON.fromJson(body, ChangePage.class);

        assertEquals(new SqliteIndexChanges(db).changesAfter(ORIGIN, 40, 5).orElseThrow(), page);
        assertEquals(IndexChange.delete(42, "2026-12-15T17:31:00Z", 84), page.changes().get(1));
        assertEquals(Map.of("pride", 50, "prejudice", 8), page.changes().get(0).postings());
    }

    @Test
    void afterAndLimitHaveDefaults() throws Exception {
        HttpResponse<String> response = get("/index/changes?origin=" + encode(ORIGIN));

        assertEquals(200, response.statusCode());
        assertEquals(2, JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("changes").size());
    }

    @Test
    void anUnknownOriginIsNotFound() throws Exception {
        HttpResponse<String> response = get("/index/changes?origin=other&after=0");

        assertEquals(404, response.statusCode());
        assertTrue(response.body().contains("NOT_FOUND"));
    }

    @Test
    void invalidParametersAreRejected() throws Exception {
        for (String query : new String[] {"", "?origin=", "?origin=x&after=-1", "?origin=x&after=abc",
                "?origin=x&limit=0", "?origin=x&limit=101"}) {
            HttpResponse<String> response = get("/index/changes" + query);
            assertEquals(400, response.statusCode(), query);
            assertTrue(response.body().contains("INVALID_PARAMETER"), query);
        }
    }

    @Test
    void anUnreadableIndexIsUnavailable() throws Exception {
        app.stop();
        Path broken = tempDir.resolve("broken.db");
        Files.writeString(broken, "not a database");
        app = Javalin.create();
        new IndexSyncRoutes(new SqliteIndexChanges(broken)).register(app);
        app.start(0);

        HttpResponse<String> response = get("/index/versions");

        assertEquals(503, response.statusCode());
        assertTrue(response.body().contains("UNAVAILABLE"));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
