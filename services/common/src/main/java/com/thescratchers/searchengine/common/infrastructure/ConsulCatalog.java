package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Finds the instances of a role through the local Consul agent (documents/cluster.md, section 8):
 * only those of this design whose readiness check passes.
 *
 * <p>Consul is optional, as everywhere else: when the agent cannot be reached the answer is an
 * empty list, so a service on one machine simply has no peers.
 */
public final class ConsulCatalog {

    /**
     * One registered instance.
     *
     * @param workerId worker that runs it ({@code meta.worker_id})
     * @param node     node of that worker ({@code meta.node})
     * @param host     address it registered
     * @param port     port of the role
     */
    public record Instance(String workerId, String node, String host, int port) {

        /** {@code host:port}, the form used in {@code locations}. */
        public String location() {
            return host + ":" + port;
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(ConsulCatalog.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final URI consulUrl;
    private final String designTag;
    private final HttpClient http;
    private volatile boolean failureLogged;

    /**
     * @param consulUrl base URL of the local Consul agent, e.g. {@code http://localhost:8500}
     * @param designTag {@code design-a} or {@code design-b}
     */
    public ConsulCatalog(URI consulUrl, String designTag) {
        this.consulUrl = Objects.requireNonNull(consulUrl, "consulUrl");
        this.designTag = Objects.requireNonNull(designTag, "designTag");
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    }

    /** Catalog of {@code CONSUL_URL} for the design of {@code INDEX_BACKEND}. */
    public static ConsulCatalog fromConfig() {
        return new ConsulCatalog(ConsulRegistration.consulUrlFromConfig(), ConsulRegistration.designTagFromConfig());
    }

    /** The passing instances of {@code service}, or an empty list if Consul cannot be reached. Never throws. */
    public List<Instance> passing(String service) {
        URI uri = consulUrl.resolve("/v1/health/service/" + URLEncoder.encode(service, StandardCharsets.UTF_8)
                + "?passing=true&tag=" + URLEncoder.encode(designTag, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("Consul answered " + response.statusCode());
            }
            failureLogged = false;
            return parse(response.body());
        } catch (IOException | RuntimeException e) {
            if (!failureLogged) {
                LOG.warn("Cannot list the {} instances in Consul at {}: {}", service, consulUrl, e.getMessage());
                failureLogged = true;
            }
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /** Parses the answer of {@code GET /v1/health/service/<name>}. */
    static List<Instance> parse(String json) {
        List<Instance> instances = new ArrayList<>();
        JsonArray entries = JsonParser.parseString(json).getAsJsonArray();
        for (JsonElement entry : entries) {
            JsonObject service = entry.getAsJsonObject().getAsJsonObject("Service");
            JsonObject meta = service.has("Meta") && service.get("Meta").isJsonObject()
                    ? service.getAsJsonObject("Meta") : new JsonObject();
            String host = service.get("Address").getAsString();
            String workerId = meta.has("worker_id") ? meta.get("worker_id").getAsString() : service.get("ID").getAsString();
            String node = meta.has("node") ? meta.get("node").getAsString() : host;
            instances.add(new Instance(workerId, node, host, service.get("Port").getAsInt()));
        }
        return List.copyOf(instances);
    }
}
