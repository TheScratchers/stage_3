package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.Gson;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Registers one role of a worker in the local Consul agent (documents/cluster.md, section 8).
 *
 * <p>The service is registered as {@code <role>} with id {@code <role>-<WORKER_ID>}, the address
 * {@code ADVERTISE_HOST} and the role port, the tag of the design ({@code design-a} or
 * {@code design-b}, from {@code INDEX_BACKEND}), the meta {@code worker_id} and {@code node}, and an
 * HTTP check of {@code GET /ready} every 2 s (timeout 1 s) that Consul deregisters after 1 min
 * critical.
 *
 * <p>The service never depends on Consul: registration runs in the background, and every
 * {@code interval} (10 s) it checks that the instance is still known to the agent and registers it
 * again when it is not, so an instance comes back on its own after a Consul restart or a long
 * network isolation. {@link #close()} deregisters it on a graceful shutdown.
 */
public final class ConsulRegistration implements AutoCloseable {

    /** How often the registration is checked and repeated when missing. */
    public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(10);

    private static final Logger LOG = LoggerFactory.getLogger(ConsulRegistration.class);
    private static final Gson GSON = new Gson();
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private final URI consulUrl;
    private final String role;
    private final int port;
    private final WorkerIdentity identity;
    private final String designTag;
    private final Duration interval;
    private final HttpClient http;
    private final ScheduledExecutorService scheduler;
    private volatile boolean registered;
    private volatile boolean failureLogged;

    /**
     * @param consulUrl base URL of the local Consul agent, e.g. {@code http://localhost:8500}
     * @param role      {@code crawler}, {@code indexer} or {@code search}
     * @param port      port the role listens on
     * @param identity  worker identity (address, worker id, node)
     * @param designTag {@code design-a} or {@code design-b}
     * @param interval  how often the registration is checked
     */
    public ConsulRegistration(URI consulUrl, String role, int port, WorkerIdentity identity, String designTag,
                              Duration interval) {
        this.consulUrl = Objects.requireNonNull(consulUrl, "consulUrl");
        this.role = Objects.requireNonNull(role, "role");
        this.port = port;
        this.identity = Objects.requireNonNull(identity, "identity");
        this.designTag = Objects.requireNonNull(designTag, "designTag");
        this.interval = Objects.requireNonNull(interval, "interval");
        this.http = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "consul-registration");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Registration of {@code role} on {@code port} with {@code CONSUL_URL} and {@code INDEX_BACKEND}. */
    public static ConsulRegistration fromConfig(String role, int port, WorkerIdentity identity) {
        return new ConsulRegistration(consulUrlFromConfig(), role, port, identity, designTagFromConfig(), DEFAULT_INTERVAL);
    }

    /** Tag of the design selected by {@code INDEX_BACKEND}: {@code design-b} for Hazelcast, else {@code design-a}. */
    public static String designTagFromConfig() {
        return "hazelcast".equalsIgnoreCase(Config.get("INDEX_BACKEND", "sqlite")) ? "design-b" : "design-a";
    }

    /** {@code CONSUL_URL} (default {@code http://localhost:8500}) without a trailing slash. */
    public static URI consulUrlFromConfig() {
        return URI.create(stripTrailingSlash(Config.get("CONSUL_URL", "http://localhost:8500")));
    }

    /** Consul service id of this instance: {@code <role>-<WORKER_ID>}. */
    public String serviceId() {
        return role + "-" + identity.workerId();
    }

    /** Registers the instance now and keeps the registration alive in the background. */
    public ConsulRegistration start() {
        scheduler.scheduleWithFixedDelay(this::ensureRegistered, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        return this;
    }

    /** Whether the last attempt left the instance registered in the agent. */
    public boolean isRegistered() {
        return registered;
    }

    /** Registers the instance unless the agent already knows it. Never throws. */
    void ensureRegistered() {
        try {
            if (registered && isKnownToAgent()) {
                return;
            }
            send(HttpRequest.newBuilder(consulUrl.resolve("/v1/agent/service/register"))
                    .PUT(HttpRequest.BodyPublishers.ofString(registrationJson())));
            if (!registered) {
                LOG.info("Registered {} in Consul at {} ({}:{})", serviceId(), consulUrl, identity.advertiseHost(), port);
            }
            registered = true;
            failureLogged = false;
        } catch (IOException | RuntimeException e) {
            registered = false;
            if (!failureLogged) {
                LOG.warn("Cannot register {} in Consul at {}: {}; retrying every {} s",
                        serviceId(), consulUrl, e.getMessage(), interval.toSeconds());
                failureLogged = true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean isKnownToAgent() throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(consulUrl.resolve("/v1/agent/service/" + serviceId()))
                        .timeout(REQUEST_TIMEOUT).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) {
            LOG.warn("{} is no longer registered in Consul; registering it again", serviceId());
            return false;
        }
        return response.statusCode() == 200;
    }

    /** JSON body of the agent's {@code PUT /v1/agent/service/register}. */
    String registrationJson() {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("HTTP", "http://" + identity.advertiseHost() + ":" + port + "/ready");
        check.put("Interval", "2s");
        check.put("Timeout", "1s");
        check.put("DeregisterCriticalServiceAfter", "1m");

        Map<String, Object> service = new LinkedHashMap<>();
        service.put("ID", serviceId());
        service.put("Name", role);
        service.put("Address", identity.advertiseHost());
        service.put("Port", port);
        service.put("Tags", List.of(designTag));
        service.put("Meta", Map.of("worker_id", identity.workerId(), "node", identity.nodeName()));
        service.put("Check", check);
        return GSON.toJson(service);
    }

    private void send(HttpRequest.Builder request) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request.timeout(REQUEST_TIMEOUT).build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Consul answered " + response.statusCode() + ": " + response.body().strip());
        }
    }

    /** Stops keeping the registration alive and deregisters the instance. */
    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            send(HttpRequest.newBuilder(consulUrl.resolve("/v1/agent/service/deregister/" + serviceId()))
                    .PUT(HttpRequest.BodyPublishers.noBody()));
            LOG.info("Deregistered {} from Consul", serviceId());
        } catch (IOException | RuntimeException e) {
            LOG.warn("Cannot deregister {} from Consul: {}", serviceId(), e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        registered = false;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
