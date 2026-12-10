package com.thescratchers.searchengine.common.infrastructure;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsulCatalogTest {

    private static final String TWO_CRAWLERS = """
            [{"Node":{"Node":"n1"},"Service":{"ID":"crawler-n1-w1","Service":"crawler","Address":"10.0.0.1","Port":7001,
              "Tags":["design-a"],"Meta":{"worker_id":"n1-w1","node":"n1"}},"Checks":[]},
             {"Node":{"Node":"n2"},"Service":{"ID":"crawler-n2-w1","Service":"crawler","Address":"10.0.0.2","Port":7011,
              "Tags":["design-a"],"Meta":{"worker_id":"n2-w1","node":"n2"}},"Checks":[]}]
            """;

    private HttpServer consul;

    @AfterEach
    void stop() {
        if (consul != null) {
            consul.stop(0);
        }
    }

    @Test
    void listsThePassingInstancesOfTheDesign() throws IOException {
        AtomicReference<URI> asked = new AtomicReference<>();
        consul = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        consul.createContext("/v1/health/service/", exchange -> {
            asked.set(exchange.getRequestURI());
            byte[] body = TWO_CRAWLERS.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        consul.start();

        List<ConsulCatalog.Instance> crawlers =
                new ConsulCatalog(URI.create("http://127.0.0.1:" + consul.getAddress().getPort()), "design-a")
                        .passing("crawler");

        assertEquals(List.of(new ConsulCatalog.Instance("n1-w1", "n1", "10.0.0.1", 7001),
                new ConsulCatalog.Instance("n2-w1", "n2", "10.0.0.2", 7011)), crawlers);
        assertEquals("10.0.0.2:7011", crawlers.get(1).location());
        assertEquals("/v1/health/service/crawler", asked.get().getPath());
        assertEquals("passing=true&tag=design-a", asked.get().getQuery());
    }

    @Test
    void withoutConsulThereAreNoInstances() {
        ConsulCatalog catalog = new ConsulCatalog(URI.create("http://127.0.0.1:1"), "design-a");

        assertTrue(catalog.passing("crawler").isEmpty());
    }
}
