package com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg;

import com.sun.net.httpserver.HttpServer;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GutenbergHttpClientTest {

    private static final Duration DEADLINE = Duration.ofMillis(500);

    private HttpServer server;
    private final CountDownLatch stop = new CountDownLatch(1);

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/cache/epub/1/pg1.txt", exchange -> {
            byte[] body = "complete text".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        // Sends the headers at once, then one byte of body, then stalls far beyond the deadline.
        server.createContext("/cache/epub/2/pg2.txt", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            out.write('x');
            out.flush();
            try {
                stop.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
    }

    @AfterEach
    void stopServer() {
        stop.countDown();
        server.stop(0);
    }

    private GutenbergHttpClient client() {
        return new GutenbergHttpClient("http://localhost:" + server.getAddress().getPort(), DEADLINE);
    }

    @Test
    void returnsTheCompleteBody() throws DownloadException {
        assertEquals("complete text", client().fetch(1));
    }

    @Test
    void theDeadlineAlsoCoversABodyThatNeverCompletes() {
        long start = System.nanoTime();

        DownloadException error = assertThrows(DownloadException.class, () -> client().fetch(2));

        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertEquals(DownloadException.Reason.UPSTREAM_ERROR, error.reason());
        assertTrue(elapsedMs < DEADLINE.toMillis() + 2_000,
                "fetch must give up shortly after the deadline but took " + elapsedMs + " ms");
    }

    @Test
    void anUnreachableServerIsAnUpstreamError() {
        GutenbergHttpClient unreachable = new GutenbergHttpClient("http://localhost:1", DEADLINE);

        DownloadException error = assertThrows(DownloadException.class, () -> unreachable.fetch(1));

        assertEquals(DownloadException.Reason.UPSTREAM_ERROR, error.reason());
    }
}
