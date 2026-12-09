package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.Gson;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bodies of {@code GET /health} and {@code GET /ready}, the same in every role
 * (documents/cluster.md, section 6.2). Each service registers both routes with its web framework
 * and uses these methods to answer them.
 */
public final class HealthEndpoints {

    private static final Gson GSON = new Gson();

    private HealthEndpoints() {
    }

    /** Body of {@code GET /health}: liveness, always {@code UP} while the process runs. */
    public static String health(String service, WorkerIdentity identity) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", service);
        body.put("status", "UP");
        body.put("worker_id", identity.workerId());
        body.put("node", identity.nodeName());
        return GSON.toJson(body);
    }

    /** Answer of {@code GET /ready}: {@code 200} when ready, {@code 503} with the reason when not. */
    public static Response ready(String service, WorkerIdentity identity, Readiness readiness) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", service);
        body.put("ready", readiness.ready());
        body.put("worker_id", identity.workerId());
        body.put("node", identity.nodeName());
        if (!readiness.ready()) {
            body.put("reason", readiness.reason());
        }
        return new Response(readiness.ready() ? 200 : 503, GSON.toJson(body));
    }

    /** Status code and JSON body of an answer. */
    public record Response(int status, String body) {
    }
}
