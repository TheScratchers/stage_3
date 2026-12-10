package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** A Consul agent that reports a fixed set of passing crawlers. */
final class FakeConsul implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile List<ConsulCatalog.Instance> crawlers = List.of();

    FakeConsul() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/health/service/crawler", exchange -> {
            requests.incrementAndGet();
            List<Map<String, Object>> entries = crawlers.stream().map(i -> Map.<String, Object>of("Service", Map.of(
                    "ID", "crawler-" + i.workerId(), "Address", i.host(), "Port", i.port(),
                    "Meta", Map.of("worker_id", i.workerId(), "node", i.node())))).toList();
            byte[] body = new Gson().toJson(entries).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    void crawlers(ConsulCatalog.Instance... instances) {
        crawlers = List.of(instances);
    }

    int requests() {
        return requests.get();
    }

    ConsulCatalog catalog() {
        return new ConsulCatalog(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "design-a");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
