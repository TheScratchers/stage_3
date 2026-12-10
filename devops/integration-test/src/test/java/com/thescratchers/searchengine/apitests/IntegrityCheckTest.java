package com.thescratchers.searchengine.apitests;

import com.sun.net.httpserver.HttpServer;
import com.thescratchers.searchengine.apitests.IntegrityCheck.BookReport;
import com.thescratchers.searchengine.apitests.IntegrityCheck.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The book statuses of the integrity check (statement section 5.3) against fake crawlers and gateway. */
class IntegrityCheckTest {

    @TempDir
    Path expected;

    private final List<HttpServer> servers = new ArrayList<>();

    @AfterEach
    void stop() {
        servers.forEach(server -> server.stop(0));
    }

    /** A crawler holding {@code books}: book id to its "header|body". */
    private String crawler(Map<Integer, String> books) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/documents/", exchange -> {
            String[] path = exchange.getRequestURI().getPath().split("/");
            String book = books.get(Integer.parseInt(path[2]));
            String body = book == null || (path.length > 3 && book.equals("GONE")) ? null
                    : path.length == 3 ? "{}" : book.split("\\|")[path[3].equals("header") ? 0 : 1];
            respond(exchange, body);
        });
        server.start();
        servers.add(server);
        return "127.0.0.1:" + server.getAddress().getPort();
    }

    /** A gateway whose search sees {@code indexed}. */
    private String gateway(Set<Integer> indexed) throws IOException {
        return gateway(indexed, Map.of());
    }

    /** A gateway whose search sees {@code indexed} and answers {@code /api/search?q=<word>} with {@code answers}. */
    private String gateway(Set<Integer> indexed, Map<String, String> answers) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/search", exchange ->
                respond(exchange, answers.get(exchange.getRequestURI().getQuery().substring(2))));
        server.createContext("/api/books/", exchange -> {
            String id = exchange.getRequestURI().getPath().substring("/api/books/".length());
            respond(exchange, indexed.contains(Integer.parseInt(id)) ? "{}" : null);
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api";
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String body) throws IOException {
        byte[] bytes = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return "127.0.0.1:" + socket.getLocalPort();
        }
    }

    private void expect(int bookId, String header, String body) throws IOException {
        Files.writeString(expected.resolve(bookId + ".header.txt"), header);
        Files.writeString(expected.resolve(bookId + ".body.txt"), body);
    }

    @Test
    void classifiesEveryBookAndReportsWhetherSearchSeesIt() throws Exception {
        for (int book : List.of(1, 2, 3, 4)) {
            expect(book, "h" + book, "b" + book);
        }
        String n1 = crawler(Map.of(1, "h1|b1", 2, "h2|b2", 3, "h3|b3"));
        String n2 = crawler(Map.of(1, "h1|b1", 2, "h2|CHANGED"));
        String gateway = gateway(Set.of(1, 2));

        IntegrityCheck.Report report = new IntegrityCheck(List.of(n1, n2), gateway, 2, expected, Map.of(), Map.of())
                .check(List.of(1, 2, 3, 4), null);

        List<BookReport> books = report.books();
        assertEquals(Status.OK, books.get(0).status());
        assertTrue(books.get(0).searchable());
        assertEquals(Status.CORRUPT, books.get(1).status());
        assertEquals(List.of(n2), books.get(1).corrupt());
        assertEquals(Status.UNDER_REPLICATED, books.get(2).status());
        assertFalse(books.get(2).searchable());
        // Every crawler answered and none holds book 4: it is lost, not just out of reach.
        assertEquals(Status.LOST, books.get(3).status());
        assertFalse(report.intact());
    }

    @Test
    void aBookOnlyOnADownNodeIsInaccessibleNotLost() throws Exception {
        expect(5, "h5", "b5");
        String up = crawler(Map.of());
        String down = closedPort();

        BookReport book = new IntegrityCheck(List.of(up, down), null, 2, expected, Map.of(), Map.of()).checkBook(5);

        assertEquals(Status.INACCESSIBLE, book.status());
        assertEquals(List.of(down), book.unreachable());
    }

    @Test
    void withoutExpectedFilesTheBaselineOfTheRunIsTheReference() throws Exception {
        String n1 = crawler(Map.of(8, "h8|b8", 9, "h9|b9"));
        String n2 = crawler(Map.of(8, "h8|b8", 9, "h9|OTHER"));
        Path csv = expected.resolve("integrity-before.csv");

        // Before the fault, with no corpus files: copies of book 9 disagree, so one is reported.
        IntegrityCheck.Report before = new IntegrityCheck(List.of(n1, n2), null, 2, null, Map.of(), Map.of())
                .check(List.of(8, 9), null);
        assertEquals(Status.OK, before.books().get(0).status());
        assertEquals(List.of(n2), before.books().get(1).corrupt());
        IntegrityCheck.writeCsv(before, csv);

        // After the fault only n2 is left: its copy of book 8 is checked against the baseline.
        String after = crawler(Map.of(8, "h8|CHANGED"));
        BookReport book = new IntegrityCheck(List.of(after), null, 1, null, IntegrityCheck.readBaseline(csv), Map.of())
                .checkBook(8);
        assertEquals(Status.CORRUPT, book.status());
        assertEquals(before.books().get(0).sha256(), book.sha256());
    }

    @Test
    void aCopyThatStopsAnsweringBetweenRequestsIsOutOfReachNotCorrupt() throws Exception {
        String n1 = crawler(Map.of(6, "GONE"));

        BookReport book = new IntegrityCheck(List.of(n1), null, 1, null, Map.of(), Map.of()).checkBook(6);

        assertEquals(Status.INACCESSIBLE, book.status());
        assertEquals(List.of(n1), book.unreachable());
    }

    @Test
    void searchesAreComparedWithTheAnswersOfTheBaseline() throws Exception {
        expect(7, "h7", "b7");
        Path cases = expected.resolve("cases.json");
        Files.writeString(cases, """
                {"cases": [
                  {"name": "whale, as in the corpus", "path": "/search?q=whale", "status": 200, "body": {"total": 1}},
                  {"name": "river, title edited since", "path": "/search?q=river", "status": 200, "body": {"title": "Old"}}
                ]}""");
        String n1 = crawler(Map.of(7, "h7|b7"));
        Path csv = expected.resolve("integrity-before.csv");

        // Before: every search answers; the edited title only differs from the fixed corpus.
        IntegrityCheck.Report before = new IntegrityCheck(List.of(n1),
                gateway(Set.of(7), Map.of("whale", "{\"total\": 1}", "river", "{\"title\": \"New\"}")), 1, null,
                Map.of(), Map.of()).check(List.of(7), cases);
        assertTrue(before.intact(), IntegrityCheck.summary(before));
        assertEquals(1, before.searchesAsExpected());
        IntegrityCheck.writeCsv(before, csv);
        IntegrityCheck.writeSearches(before, expected.resolve("integrity-before-searches.csv"));
        Map<String, String> searches = IntegrityCheck.readSearchBaseline(expected.resolve("integrity-before-searches.csv"));

        // After: the same answers are intact; a search that answers differently is not.
        String same = gateway(Set.of(7), Map.of("whale", "{\"total\": 1}", "river", "{\"title\": \"New\"}"));
        assertTrue(new IntegrityCheck(List.of(n1), same, 1, null, IntegrityCheck.readBaseline(csv), searches)
                .check(List.of(7), cases).intact());
        String changed = gateway(Set.of(7), Map.of("whale", "{\"total\": 0}", "river", "{\"title\": \"New\"}"));
        IntegrityCheck.Report after = new IntegrityCheck(List.of(n1), changed, 1, null, IntegrityCheck.readBaseline(csv),
                searches).check(List.of(7), cases);
        assertFalse(after.intact());
        assertTrue(IntegrityCheck.summary(after).contains("FAIL whale, as in the corpus"), IntegrityCheck.summary(after));
    }

    @Test
    void aHealthyClusterIsIntact() throws Exception {
        expect(7, "h7", "b7");
        String n1 = crawler(Map.of(7, "h7|b7"));
        String n2 = crawler(Map.of(7, "h7|b7"));

        IntegrityCheck.Report report = new IntegrityCheck(List.of(n1, n2), gateway(Set.of(7)), 2, expected, Map.of(), Map.of())
                .check(List.of(7), null);

        assertTrue(report.intact());
        assertTrue(IntegrityCheck.summary(report).endsWith("INTACT\n"));
    }
}
