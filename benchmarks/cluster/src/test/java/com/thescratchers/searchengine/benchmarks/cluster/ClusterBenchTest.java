package com.thescratchers.searchengine.benchmarks.cluster;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The measurements of the cluster benchmark against fake crawlers, indexers and search instances. */
class ClusterBenchTest {

    private final List<HttpServer> servers = new CopyOnWriteArrayList<>();
    private final Http http = new Http(Duration.ofSeconds(2));

    @AfterEach
    void stop() {
        servers.forEach(server -> server.stop(0));
    }

    @Test
    void freshnessWaitsForEverySearchInstanceAndReportsOneThatNeverCatchesUp() throws Exception {
        AtomicLong updatedAt = new AtomicLong(Long.MAX_VALUE);
        String indexer = server("/index/update/", exchange -> {
            updatedAt.set(System.nanoTime());
            respond(exchange, 200, "{}");
        });
        // One instance applies the update 150 ms after the commit, the other never does.
        String lagging = searchInstance(() -> System.nanoTime() - updatedAt.get() > 150_000_000L);
        String stuck = searchInstance(() -> false);

        List<Freshness.Sample> samples = new Freshness(http, Duration.ofMillis(10), Duration.ofMillis(800))
                .run(List.of(84), indexer, List.of(lagging, stuck));

        Freshness.Sample first = samples.get(0);
        assertTrue(first.millis() >= 150 && first.millis() < 800, "visible after " + first.millis() + " ms");
        assertEquals(-1, samples.get(1).millis());
        assertEquals(List.of(new Freshness.Sample(84, "all", -1)), Freshness.allInstances(samples));
        assertTrue(Freshness.anyNotSeen(samples));
        assertTrue(Freshness.summary(samples).contains("all,1,1,,,"));
    }

    @Test
    void ingestionAndIndexingCompleteWhenTheWholeBatchIsCountedOverEveryIndexer() throws Exception {
        List<Integer> crawled = new CopyOnWriteArrayList<>();
        String crawler = crawler(crawled);
        // Design A: each indexer counts its own books (one already there at the start).
        String odd = server("/index/status", exchange -> respond(exchange, 200,
                "{\"books_indexed\":" + (1 + crawled.stream().filter(id -> id % 2 == 1).count()) + "}"));
        String even = server("/index/status", exchange -> respond(exchange, 200,
                "{\"books_indexed\":" + crawled.stream().filter(id -> id % 2 == 0).count() + "}"));

        IngestIndex.Result result = new IngestIndex(http, Duration.ofMillis(10), Duration.ofSeconds(5))
                .run(List.of(1, 2, 3, 4), List.of(crawler), List.of(odd, even), IngestIndex.Count.SUM, List.of());

        assertEquals(List.of(1, 2, 3, 4), crawled);
        assertTrue(result.ingestedMillis() >= 0 && result.indexedMillis() >= result.ingestedMillis());
        assertEquals(4, result.progress().get(result.progress().size() - 1).indexed());
        assertTrue(result.summary().get(1).startsWith("4,"));
        assertEquals(-1, result.visibleMillis());
    }

    @Test
    void theBatchIsVisibleWhenTheSlowestSearchInstanceServesAllOfIt() throws Exception {
        List<Integer> crawled = new CopyOnWriteArrayList<>();
        AtomicLong committedAt = new AtomicLong(Long.MAX_VALUE);
        String crawler = crawler(crawled);
        String indexer = server("/index/status", exchange -> {
            if (crawled.size() == 2) {
                committedAt.compareAndSet(Long.MAX_VALUE, System.nanoTime());
            }
            respond(exchange, 200, "{\"books_indexed\":" + (5 + crawled.size()) + "}");
        });
        String current = server("/search/filters", exchange -> respond(exchange, 200,
                "{\"total_books\":" + (5 + crawled.size()) + "}"));
        // A copy that pulls the batch 150 ms after the commit.
        String lagging = server("/search/filters", exchange -> respond(exchange, 200,
                "{\"total_books\":" + (System.nanoTime() - committedAt.get() > 150_000_000L ? 7 : 5) + "}"));

        IngestIndex.Result result = new IngestIndex(http, Duration.ofMillis(10), Duration.ofSeconds(5))
                .run(List.of(1, 2), List.of(crawler), List.of(indexer), IngestIndex.Count.MAX, List.of(current, lagging));

        assertTrue(result.visibleMillis() >= 150 && result.visibleMillis() > result.indexedMillis(),
                "indexed " + result.indexedMillis() + " ms, visible " + result.visibleMillis() + " ms");
    }

    @Test
    void aBatchAlreadyIngestedIsRefusedBecauseItsCountWouldNeverRise() throws Exception {
        String crawler = crawler(new CopyOnWriteArrayList<>(List.of(2)));
        String indexer = server("/index/status", exchange -> respond(exchange, 200, "{\"books_indexed\":1}"));

        IngestIndex ingest = new IngestIndex(http, Duration.ofMillis(10), Duration.ofSeconds(1));
        assertThrows(IllegalStateException.class,
                () -> ingest.run(List.of(1, 2), List.of(crawler), List.of(indexer), IngestIndex.Count.MAX, List.of()));
    }

    @Test
    void equivalenceIgnoresIndexingTimesButNotTheOrderOfTheResults() {
        String a = Equivalence.canonical("{\"book_id\":84,\"indexed_at\":\"2026-12-10T10:00:00Z\",\"results\":[1,2]}");
        String b = Equivalence.canonical("{\"book_id\":84,\"indexed_at\":\"2026-12-10T11:00:00Z\",\"results\":[1,2]}");
        String swapped = Equivalence.canonical("{\"book_id\":84,\"results\":[2,1]}");

        assertEquals(a, b);
        assertEquals(Equivalence.canonical("{\"total_books\":20,\"index_updated_at\":\"2026-12-10T10:00:00.248017Z\"}"),
                Equivalence.canonical("{\"total_books\":20,\"index_updated_at\":\"2026-12-10T11:00:00.506Z\"}"));
        assertEquals(List.of("search"), Equivalence.differences(Map.of("book", "200 " + a, "search", "200 " + a),
                Map.of("book", "200 " + b, "search", "200 " + swapped)));
        assertEquals(Set.of("only-in-b"), Set.copyOf(Equivalence.differences(Map.of(), Map.of("only-in-b", "200 {}"))));
    }

    /** A crawler that queues on {@code POST /crawl/{id}} and lists what it queued as ingested. */
    @Test
    void discoveryListsThePassingInstancesOfTheDesignFromConsul() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        String consul = server("/v1/health/service/", exchange -> {
            queries.add(exchange.getRequestURI().toString());
            respond(exchange, 200, "[{\"Service\":{\"Address\":\"10.0.0.2\",\"Port\":7003}},"
                    + "{\"Service\":{\"Address\":\"10.0.0.1\",\"Port\":7013}}]");
        });

        assertEquals(List.of("http://10.0.0.1:7013", "http://10.0.0.2:7003"),
                Discovery.instances(http, consul, "search", "design-a"));
        assertEquals(List.of("/v1/health/service/search?passing=true&tag=design-a"), queries);
        assertEquals(List.of(), Discovery.instances(http, "http://127.0.0.1:1", "search", "design-a"));
    }

    @Test
    void mirrorCopiesBooksByteForByteAndDetectsABookThatChanged(@TempDir Path tmp) throws Exception {
        // Not valid UTF-8 on purpose: the checksum must be of the raw bytes.
        byte[] book = {'G', 'u', 't', (byte) 0xE9, '\r', '\n'};
        Path source = Files.createDirectories(tmp.resolve("source"));
        Files.write(source.resolve("pg11.txt"), book);
        HttpServer served = Mirror.serve(source, 0);
        servers.add(served);
        String url = "http://127.0.0.1:" + served.getAddress().getPort();
        assertEquals(404, http.get(url + "/cache/epub/11/pg12.txt").status());

        Path mirror = tmp.resolve("mirror");
        Path checksums = tmp.resolve("books.sha256");
        assertEquals(Map.of(11, Mirror.Status.DOWNLOADED, 99, Mirror.Status.MISSING),
                Mirror.fetch(List.of(11, 99), url, mirror, checksums, Duration.ZERO));
        assertArrayEquals(book, Files.readAllBytes(mirror.resolve("pg11.txt")));
        assertEquals(Map.of("pg11.txt", Mirror.sha256(book)), Mirror.readChecksums(checksums));

        Files.writeString(mirror.resolve("pg11.txt"), "edited");
        assertEquals(Map.of(11, Mirror.Status.MISMATCH),
                Mirror.fetch(List.of(11), url, mirror, checksums, Duration.ZERO));
    }

    private String crawler(List<Integer> crawled) throws IOException {
        HttpServer server = start();
        server.createContext("/crawl/", exchange -> {
            crawled.add(Integer.parseInt(exchange.getRequestURI().getPath().substring("/crawl/".length())));
            respond(exchange, 202, "{}");
        });
        server.createContext("/ingest/list", exchange -> respond(exchange, 200, "{\"books\":" + crawled + "}"));
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** A search instance serving book 84 with a new {@code indexed_at} once {@code updated} holds. */
    private String searchInstance(java.util.function.BooleanSupplier updated) throws IOException {
        return server("/books/", exchange -> respond(exchange, 200,
                "{\"book_id\":84,\"indexed_at\":\"" + (updated.getAsBoolean() ? "new" : "old") + "\"}"));
    }

    private String server(String path, HttpHandler handler) throws IOException {
        HttpServer server = start();
        server.createContext(path, handler);
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private HttpServer start() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        servers.add(server);
        return server;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
