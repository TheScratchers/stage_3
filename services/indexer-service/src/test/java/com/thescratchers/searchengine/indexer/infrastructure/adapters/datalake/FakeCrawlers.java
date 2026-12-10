package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A Consul agent and the crawlers it lists, each serving the {@code /documents} routes of the
 * cluster contract (section 7.2) over the books it was given.
 */
final class FakeCrawlers implements AutoCloseable {

    /** One fake crawler. */
    static final class Crawler {
        final HttpServer server;
        final Map<Integer, String[]> books = new ConcurrentHashMap<>();
        final Map<Integer, List<String>> locations = new ConcurrentHashMap<>();

        Crawler() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/documents", this::handle);
            server.start();
        }

        String location() {
            return "127.0.0.1:" + server.getAddress().getPort();
        }

        Crawler holds(int bookId, String header, String body, List<String> where) {
            books.put(bookId, new String[] {header, body});
            locations.put(bookId, where);
            return this;
        }

        private void handle(HttpExchange exchange) throws IOException {
            String[] parts = exchange.getRequestURI().getPath().split("/");
            if (parts.length == 2) {
                List<DocumentsClient.Document> all = new ArrayList<>();
                books.keySet().stream().sorted().forEach(id -> all.add(document(id)));
                answer(exchange, 200, DocumentsClient.listingJson(all));
                return;
            }
            int bookId = Integer.parseInt(parts[2]);
            String[] book = books.get(bookId);
            if (book == null) {
                answer(exchange, 404, "{}");
            } else if (parts.length == 3) {
                answer(exchange, 200, DocumentsClient.GSON.toJson(document(bookId)));
            } else {
                answer(exchange, 200, parts[3].equals("header") ? book[0] : book[1]);
            }
        }

        private DocumentsClient.Document document(int bookId) {
            return new DocumentsClient.Document(bookId, "2026-12-10T10:00:00Z", locations.get(bookId));
        }
    }

    private final HttpServer consul;
    private final List<Crawler> crawlers = new ArrayList<>();
    private final List<ConsulCatalog.Instance> registered = new ArrayList<>();

    FakeCrawlers() throws IOException {
        consul = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        consul.createContext("/v1/health/service/crawler", exchange -> {
            List<Map<String, Object>> entries = registered.stream().map(i -> Map.<String, Object>of("Service", Map.of(
                    "ID", "crawler-" + i.workerId(), "Address", i.host(), "Port", i.port(),
                    "Meta", Map.of("worker_id", i.workerId(), "node", i.node())))).toList();
            answer(exchange, 200, new Gson().toJson(entries));
        });
        consul.start();
    }

    Crawler crawler(String node) throws IOException {
        Crawler crawler = new Crawler();
        crawlers.add(crawler);
        registered.add(new ConsulCatalog.Instance(node + "-w1", node, "127.0.0.1", crawler.server.getAddress().getPort()));
        return crawler;
    }

    /** Registers a crawler that does not answer. */
    void deadCrawler(String node) {
        registered.add(new ConsulCatalog.Instance(node + "-w1", node, "127.0.0.1", 1));
    }

    ConsulCatalog catalog() {
        return new ConsulCatalog(URI.create("http://127.0.0.1:" + consul.getAddress().getPort()), "design-a");
    }

    private static void answer(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        crawlers.forEach(c -> c.server.stop(0));
        consul.stop(0);
    }
}
