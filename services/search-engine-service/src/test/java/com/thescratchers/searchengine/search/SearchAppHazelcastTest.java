package com.thescratchers.searchengine.search;

import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A Design B search instance starts without the cluster and is ready only while its client is connected. */
class SearchAppHazelcastTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "127.0.0.1");

    private SearchApp.Instance search;
    private HazelcastInstance member;

    @AfterEach
    void stop() {
        if (search != null) {
            search.close();
        }
        Hazelcast.shutdownAll();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + search.app().port() + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Test
    void startsWithoutAMemberAndBecomesReadyWhenTheClientConnects() throws Exception {
        int port = freePort();
        HazelcastSettings settings = new HazelcastSettings(List.of("127.0.0.1:" + port), port, 0,
                "search-" + UUID.randomUUID(), null, false);

        search = SearchApp.startHazelcast(0, settings.asyncClientConfig(), null, IDENTITY);

        assertEquals(200, get("/health").statusCode());
        HttpResponse<String> notReady = get("/ready");
        assertEquals(503, notReady.statusCode());
        assertTrue(notReady.body().contains("Hazelcast client is not connected"), notReady.body());
        assertTrue(get("/search?q=time").statusCode() >= 500, "a search cannot be answered without the cluster");

        member = Hazelcast.newHazelcastInstance(settings.memberConfig().setProperty("hazelcast.wait.seconds.before.join", "0"));

        long deadline = System.currentTimeMillis() + 30_000;
        while (get("/ready").statusCode() != 200 && System.currentTimeMillis() < deadline) {
            Thread.sleep(250);
        }
        assertEquals(200, get("/ready").statusCode());
        HttpResponse<String> empty = get("/search?q=time");
        assertEquals(200, empty.statusCode(), empty.body());
        assertTrue(empty.body().contains("\"total\":0") || empty.body().contains("\"total\": 0"), empty.body());

        // Losing every member makes the instance not ready again (the chaos runs exercise this)...
        member.shutdown();
        deadline = System.currentTimeMillis() + 60_000;
        while (get("/ready").statusCode() != 503 && System.currentTimeMillis() < deadline) {
            Thread.sleep(250);
        }
        HttpResponse<String> lost = get("/ready");
        assertEquals(503, lost.statusCode(), lost.body());
        assertTrue(lost.body().contains("Hazelcast client is not connected"), lost.body());

        // ...and ready again, by itself, when a member is back.
        member = Hazelcast.newHazelcastInstance(settings.memberConfig().setProperty("hazelcast.wait.seconds.before.join", "0"));
        deadline = System.currentTimeMillis() + 60_000;
        while (get("/ready").statusCode() != 200 && System.currentTimeMillis() < deadline) {
            Thread.sleep(250);
        }
        assertEquals(200, get("/ready").statusCode());
    }
}
