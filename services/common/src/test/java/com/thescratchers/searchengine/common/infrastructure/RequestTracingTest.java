package com.thescratchers.searchengine.common.infrastructure;

import io.javalin.Javalin;
import io.javalin.http.HandlerType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTracingTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "10.0.0.2");

    private final List<String> requestIds = new ArrayList<>();
    private Javalin app;

    @BeforeEach
    void setUp() {
        app = Javalin.create();
        RequestTracing.install(app, IDENTITY, new RequestTracing.TaskRoute(HandlerType.POST, "/ingest/{book_id}", TaskLog.INGEST));
        app.post("/ingest/{book_id}", ctx -> {
            requestIds.add(RequestTracing.requestId(ctx));
            ctx.result("ok");
        });
        app.start(0);
    }

    @AfterEach
    void tearDown() {
        app.stop();
    }

    @Test
    void reusesTheIncomingRequestIdAndReportsTheWorker() throws Exception {
        HttpResponse<String> response = send("/ingest/1342", "abc-123");

        assertEquals("abc-123", response.headers().firstValue("X-Request-Id").orElseThrow());
        assertEquals("n2-w1", response.headers().firstValue("X-Worker-Id").orElseThrow());
        assertEquals(List.of("abc-123"), requestIds);
    }

    @Test
    void createsARequestIdWhenNoneOrAnUnsafeOneIsSent() throws Exception {
        String created = send("/ingest/1342", null).headers().firstValue("X-Request-Id").orElseThrow();
        String replaced = send("/ingest/1342", "bad id with=spaces").headers().firstValue("X-Request-Id").orElseThrow();

        assertEquals(36, created.length());
        assertNotEquals("bad id with=spaces", replaced);
        assertEquals(List.of(created, replaced), requestIds);
    }

    @Test
    void unknownRoutesAlsoCarryTheHeaders() throws Exception {
        HttpResponse<String> response = send("/nowhere", null);

        assertEquals(404, response.statusCode());
        assertTrue(response.headers().firstValue("X-Worker-Id").isPresent());
    }

    @Test
    void taskLineHasTheContractFormat() {
        assertEquals("task=index task_id=t-1 book_id=1342 worker=n2-w1 node=n2 outcome=ok ms=12",
                new TaskLog(IDENTITY).line(TaskLog.INDEX, "t-1", 1342, TaskLog.OK, 12));
        assertEquals("task=search task_id=- book_id=- worker=n2-w1 node=n2 outcome=failed ms=0",
                new TaskLog(IDENTITY).line(TaskLog.SEARCH, null, null, TaskLog.FAILED, 0));
    }

    private HttpResponse<String> send(String path, String requestId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (requestId != null) {
            request.header("X-Request-Id", requestId);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
