package com.thescratchers.searchengine.search;

import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteIndexCopy;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A Design A search instance over its own copy, pulling over real HTTP. The peer standing in for an
 * indexer serves {@link IndexSyncRoutes} over a hand-filled feed; the in-process cluster test with
 * real indexers is in the integration tests.
 */
class SearchAppCopyTest {

    private static final String ORIGIN = "n1-w1:3f2a";
    private static final Duration MAX_LAG = Duration.ofSeconds(10);
    private static final Duration WAIT = Duration.ofSeconds(15);

    @TempDir
    Path dir;

    private final List<AutoCloseable> running = new ArrayList<>();
    private SqliteIndexCopy indexerFeed;

    @AfterEach
    void tearDown() throws Exception {
        for (int i = running.size() - 1; i >= 0; i--) {
            running.get(i).close();
        }
    }

    @Test
    void searchesItsCopyAndPicksUpNewChangesWithThePeriodicPull() throws Exception {
        String indexer = startIndexer();
        indexerFeed.apply(page(1, upsert(1, 1342, "Pride and Prejudice", "pride")));
        Path copyDb = dir.resolve("search-1/datamarts/" + SearchApp.SEARCH_COPY_FILE);

        SearchApp.Instance search = startSearch(copyDb, List.of(indexer));

        awaitTrue(() -> get(search, "/search?q=pride").contains("\"book_id\":1342"));
        assertTrue(Files.exists(copyDb));
        awaitTrue(() -> search.replicator().state().caughtUp());
        assertEquals("{\"versions\":{\"" + ORIGIN + "\":1}}", get(search, "/index/versions"));

        indexerFeed.apply(page(2, upsert(2, 158, "Emma", "emma")));
        awaitTrue(() -> get(search, "/search?q=emma").contains("\"book_id\":158"));
    }

    @Test
    void aNewCopyIsCompletedFromAnotherCopyWhenTheIndexerIsDown() throws Exception {
        String indexer = startIndexer();
        indexerFeed.apply(page(1, upsert(1, 1342, "Pride and Prejudice", "pride")));
        SearchApp.Instance first = startSearch(dir.resolve("search-1/copy.db"), List.of(indexer));
        awaitTrue(() -> get(first, "/search?q=pride").contains("\"book_id\":1342"));
        running.remove(0).close(); // the indexer, started first

        SearchApp.Instance second = startSearch(dir.resolve("search-2/copy.db"),
                List.of(indexer, "localhost:" + first.app().port()));

        awaitTrue(() -> get(second, "/search?q=pride").contains("\"book_id\":1342"));
        awaitTrue(() -> second.replicator().state().caughtUp());
    }

    private String startIndexer() throws Exception {
        indexerFeed = new SqliteIndexCopy(dir.resolve("indexer/datamart.db"));
        Javalin app = Javalin.create();
        new IndexSyncRoutes(indexerFeed.feed()).register(app);
        app.start(0);
        running.add(app::stop);
        return "localhost:" + app.port();
    }

    private SearchApp.Instance startSearch(Path copyDb, List<String> peers) throws Exception {
        SearchApp.Instance instance = SearchApp.startCopy(0, copyDb, peers, MAX_LAG, null,
                new WorkerIdentity("n2", "n2-w1", "127.0.0.1"));
        running.add(instance);
        return instance;
    }

    private static ChangePage page(long upTo, IndexChange change) {
        return new ChangePage(ORIGIN, upTo, List.of(change));
    }

    private static IndexChange upsert(long version, int bookId, String title, String term) {
        return new IndexChange(version, ChangeType.UPSERT, "2026-12-10T10:00:0" + version + "Z",
                new BookRecord(bookId, title, "Jane Austen", "en", 1998), Map.of(term, 3));
    }

    private static String get(SearchApp.Instance instance, String path) {
        try {
            return HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + instance.app().port() + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "condition not met within " + WAIT);
            Thread.sleep(50);
        }
    }
}
