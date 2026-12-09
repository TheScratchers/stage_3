package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsulRegistrationTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "10.0.0.2");

    /** A minimal Consul agent: it keeps the registered service bodies by id and logs every request. */
    private HttpServer agent;
    private final Map<String, String> services = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startAgent() throws IOException {
        agent = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        agent.createContext("/v1/agent/service/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            requests.add(method + " " + path);
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status = 200;
            String answer = "";
            if (method.equals("PUT") && path.equals("/v1/agent/service/register")) {
                services.put(JsonParser.parseString(body).getAsJsonObject().get("ID").getAsString(), body);
            } else if (method.equals("PUT") && path.startsWith("/v1/agent/service/deregister/")) {
                services.remove(path.substring("/v1/agent/service/deregister/".length()));
            } else if (method.equals("GET")) {
                String id = path.substring("/v1/agent/service/".length());
                if (services.containsKey(id)) {
                    answer = services.get(id);
                } else {
                    status = 404;
                    answer = "unknown service ID";
                }
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        agent.start();
    }

    @AfterEach
    void stopAgent() {
        agent.stop(0);
    }

    private ConsulRegistration registration(String tag) {
        URI url = URI.create("http://127.0.0.1:" + agent.getAddress().getPort());
        return new ConsulRegistration(url, "search", 7003, IDENTITY, tag, Duration.ofMillis(100));
    }

    @Test
    void registersTheInstanceAsTheContractDefines() {
        ConsulRegistration registration = registration("design-a");
        registration.ensureRegistered();

        assertTrue(registration.isRegistered());
        JsonObject service = JsonParser.parseString(services.get("search-n2-w1")).getAsJsonObject();
        assertEquals("search", service.get("Name").getAsString());
        assertEquals("10.0.0.2", service.get("Address").getAsString());
        assertEquals(7003, service.get("Port").getAsInt());
        assertEquals("design-a", service.getAsJsonArray("Tags").get(0).getAsString());
        assertEquals("n2-w1", service.getAsJsonObject("Meta").get("worker_id").getAsString());
        assertEquals("n2", service.getAsJsonObject("Meta").get("node").getAsString());
        JsonObject check = service.getAsJsonObject("Check");
        assertEquals("http://10.0.0.2:7003/ready", check.get("HTTP").getAsString());
        assertEquals("2s", check.get("Interval").getAsString());
        assertEquals("1s", check.get("Timeout").getAsString());
        assertEquals("1m", check.get("DeregisterCriticalServiceAfter").getAsString());
    }

    @Test
    void doesNotRegisterAgainWhileTheAgentKnowsTheInstance() {
        ConsulRegistration registration = registration("design-a");
        registration.ensureRegistered();
        registration.ensureRegistered();
        registration.ensureRegistered();

        assertEquals(1, requests.stream().filter(r -> r.endsWith("/register")).count());
    }

    @Test
    void registersAgainWhenTheAgentForgetsTheInstance() {
        ConsulRegistration registration = registration("design-b");
        registration.ensureRegistered();
        services.clear(); // for example, Consul restarted or deregistered it after 1 min critical

        registration.ensureRegistered();

        assertTrue(services.containsKey("search-n2-w1"));
        assertEquals(2, requests.stream().filter(r -> r.endsWith("/register")).count());
    }

    @Test
    void keepsTheRegistrationAliveInTheBackgroundAndDeregistersOnClose() throws Exception {
        ConsulRegistration registration = registration("design-a").start();
        waitUntil(() -> services.containsKey("search-n2-w1"));
        services.clear();
        waitUntil(() -> services.containsKey("search-n2-w1"));

        registration.close();

        assertFalse(services.containsKey("search-n2-w1"));
        assertFalse(registration.isRegistered());
    }

    @Test
    void neverFailsWhenConsulIsUnreachable() {
        ConsulRegistration registration = new ConsulRegistration(URI.create("http://127.0.0.1:1"), "crawler", 7001,
                IDENTITY, "design-a", Duration.ofMillis(100));

        registration.ensureRegistered();
        registration.close();

        assertFalse(registration.isRegistered());
        assertEquals("crawler-n2-w1", registration.serviceId());
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) {
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean(), "condition not reached in 2 s");
    }
}
