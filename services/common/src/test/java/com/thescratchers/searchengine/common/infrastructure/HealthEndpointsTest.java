package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthEndpointsTest {

    private static final WorkerIdentity IDENTITY = new WorkerIdentity("n2", "n2-w1", "10.0.0.2");

    @Test
    void healthReportsUpWithTheWorkerAndNode() {
        JsonObject body = JsonParser.parseString(HealthEndpoints.health("search-engine-service", IDENTITY)).getAsJsonObject();

        assertEquals("search-engine-service", body.get("service").getAsString());
        assertEquals("UP", body.get("status").getAsString());
        assertEquals("n2-w1", body.get("worker_id").getAsString());
        assertEquals("n2", body.get("node").getAsString());
    }

    @Test
    void readyAnswers200WithoutAReason() {
        HealthEndpoints.Response response = HealthEndpoints.ready("crawler-service", IDENTITY, Readiness.ok());
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();

        assertEquals(200, response.status());
        assertTrue(body.get("ready").getAsBoolean());
        assertFalse(body.has("reason"));
    }

    @Test
    void notReadyAnswers503WithTheReason() {
        HealthEndpoints.Response response =
                HealthEndpoints.ready("indexer-service", IDENTITY, Readiness.notReady("broker connection is not open"));
        JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();

        assertEquals(503, response.status());
        assertFalse(body.get("ready").getAsBoolean());
        assertEquals("broker connection is not open", body.get("reason").getAsString());
        assertEquals("n2-w1", body.get("worker_id").getAsString());
    }

    @Test
    void allChecksReportTheFirstFailure() {
        Readiness.Check check = Readiness.Check.all(
                Readiness::ok,
                () -> Readiness.notReady("first"),
                () -> Readiness.notReady("second"));

        assertEquals("first", check.check().reason());
        assertTrue(Readiness.Check.all(Readiness::ok, Readiness.Check.alwaysReady()).check().ready());
    }

    @Test
    void aCheckThatThrowsMakesTheInstanceNotReady() {
        Readiness.Check check = Readiness.Check.all(() -> {
            throw new IllegalStateException("boom");
        });

        Readiness result = check.check();
        assertFalse(result.ready());
        assertTrue(result.reason().contains("boom"));
    }
}
