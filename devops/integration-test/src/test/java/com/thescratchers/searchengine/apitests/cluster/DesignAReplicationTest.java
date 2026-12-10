package com.thescratchers.searchengine.apitests.cluster;

import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart.SqliteDatamartStore;
import com.thescratchers.searchengine.search.SearchApp;
import com.thescratchers.searchengine.search.architecture.operations.IndexReplicator;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Design A in one JVM (documents/cluster.md, section 9.1): two indexers, each writing its own
 * datamart with the real {@link SqliteDatamartStore} and serving its change feed as
 * {@code IndexerApp} does, and Search instances started with {@link SearchApp#startCopy}, each
 * pulling into its own copy over HTTP. There is no broker: the copies rely on the periodic pull.
 */
class DesignAReplicationTest {

    private static final Duration MAX_LAG = Duration.ofSeconds(10);
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final Pattern BOOK_ID = Pattern.compile("\"book_id\":(\\d+)");

    @TempDir
    Path dir;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<AutoCloseable> running = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        for (int i = running.size() - 1; i >= 0; i--) {
            running.get(i).close();
        }
    }

    @Test
    void copiesConvergeAndANewCopyIsCompletedWhileAnIndexerIsDown() throws Exception {
        Indexer n1 = startIndexer("n1");
        Indexer n2 = startIndexer("n2");
        String search1 = "localhost:" + freePort();
        String search2 = "localhost:" + freePort();
        String peers = String.join(",", n1.address(), n2.address(), search1, search2);
        SearchApp.Instance s1 = startSearch("n1", search1, peers);
        SearchApp.Instance s2 = startSearch("n2", search2, peers);

        // Each indexer indexes its own books; both copies end with all of them.
        n1.store().indexBook(book(1, "River Tales"), Map.of("river", 5));
        n1.store().indexBook(book(2, "Sea Tales (n1)"), Map.of("sea", 2));
        n2.store().indexBook(book(3, "Moor Tales"), Map.of("moor", 7, "river", 1));
        for (SearchApp.Instance search : List.of(s1, s2)) {
            awaitTrue(() -> ids(search, "river").equals(List.of(1, 3)));
            awaitTrue(() -> ids(search, "sea").equals(List.of(2)));
        }

        // Caught up and with nothing missing, both copies are in the gateway's pool.
        for (SearchApp.Instance search : List.of(s1, s2)) {
            awaitTrue(() -> status(search, "/ready") == 200);
        }

        // Book 2 is indexed again by the other indexer, later: its change wins on every copy.
        n2.store().indexBook(book(2, "Sea Tales (n2)"), Map.of("sea", 4, "ocean", 1));
        // Book 1 is removed by its indexer: the tombstone removes it from every copy.
        assertTrue(n1.store().deleteBookIndexedBefore(1, Instant.now()));
        for (SearchApp.Instance search : List.of(s1, s2)) {
            awaitTrue(() -> ids(search, "ocean").equals(List.of(2)));
            awaitTrue(() -> ids(search, "river").equals(List.of(3)));
            assertTrue(get(search, "/search?q=sea").contains("Sea Tales (n2)"));
        }

        // The first indexer stops: the copies keep its changes and stay ready.
        n1.app().stop();
        awaitTrue(() -> s1.replicator().state().ready(Instant.now()));

        // A new, empty copy is completed from the other copies and the remaining indexer,
        // including the changes of the origin that is down.
        String search3 = "localhost:" + freePort();
        SearchApp.Instance s3 = startSearch("n3", search3, peers + "," + search3);
        awaitTrue(() -> s3.replicator().state().caughtUp());

        String versions = get(s1, "/index/versions");
        assertTrue(versions.contains(n1.store().origin()) && versions.contains(n2.store().origin()), versions);
        for (SearchApp.Instance search : List.of(s2, s3)) {
            awaitTrue(() -> get(search, "/index/versions").equals(versions));
            for (String term : List.of("river", "sea", "ocean", "moor")) {
                assertEquals(ids(s1, term), ids(search, term), term);
            }
        }
    }

    @Test
    void aCopyIsNotReadyUntilItHasCaughtUpWithAPeer() throws Exception {
        // Its only peer is not listening: the copy is empty and nobody answers, so it must stay out of the pool.
        String search = "localhost:" + freePort();
        SearchApp.Instance lonely = startSearch("n1", search, "localhost:" + freePort());
        awaitTrue(() -> lonely.replicator().state().lastRoundAt() != null);
        assertEquals(503, status(lonely, "/ready"));
        assertTrue(get(lonely, "/ready").contains("no peer has answered"), get(lonely, "/ready"));

        // A copy of the same cluster with an indexer that holds data becomes ready once it has pulled it.
        Indexer indexer = startIndexer("n2");
        indexer.store().indexBook(book(1, "River Tales"), Map.of("river", 5));
        String address = "localhost:" + freePort();
        SearchApp.Instance joined = startSearch("n3", address, indexer.address());
        awaitTrue(() -> status(joined, "/ready") == 200);
        assertEquals(List.of(1), ids(joined, "river"));
    }

    private Indexer startIndexer(String node) throws Exception {
        Path datamart = dir.resolve(node).resolve("datamarts/datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(datamart, node + "-w1");
        Javalin app = Javalin.create();
        new IndexSyncRoutes(new SqliteIndexChanges(datamart)).register(app);
        app.start(0);
        running.add(app::stop);
        return new Indexer(store, app, "localhost:" + app.port());
    }

    private SearchApp.Instance startSearch(String node, String address, String indexPeers) throws Exception {
        int port = Integer.parseInt(address.substring(address.indexOf(':') + 1));
        SearchApp.Instance instance = SearchApp.startCopy(port,
                dir.resolve(node).resolve("datamarts").resolve(SearchApp.SEARCH_COPY_FILE),
                IndexReplicator.peersExcept(indexPeers, address), MAX_LAG, null,
                new WorkerIdentity(node, node + "-w1", "localhost"));
        running.add(instance);
        return instance;
    }

    private static BookRecord book(int bookId, String title) {
        return new BookRecord(bookId, title, "Author", "en", 2000);
    }

    /** Ids of the books a search instance returns for {@code term}, in result order. */
    private List<Integer> ids(SearchApp.Instance search, String term) {
        List<Integer> ids = new ArrayList<>();
        Matcher matcher = BOOK_ID.matcher(get(search, "/search?q=" + term));
        while (matcher.find()) {
            ids.add(Integer.parseInt(matcher.group(1)));
        }
        return ids;
    }

    private String get(SearchApp.Instance search, String path) {
        try {
            return http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + search.app().port() + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int status(SearchApp.Instance search, String path) {
        try {
            return http.send(HttpRequest.newBuilder(
                            URI.create("http://localhost:" + search.app().port() + path)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "condition not met within " + WAIT);
            Thread.sleep(100);
        }
    }

    private record Indexer(SqliteDatamartStore store, Javalin app, String address) {
    }
}
