package com.thescratchers.searchengine.apitests.pipeline;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Starts the whole system as on the Stage 2 host (broker, Ingestion, Indexing and Search, each one
 * from its executable jar in its own JVM), loads the fixed corpus through the public Ingestion API
 * and waits until the choreography has indexed every book and Search has seen it.
 *
 * <p>Every run uses a fresh {@code DATA_DIR} and free ports, so it never touches an existing
 * deployment. The processes' output goes to {@code DATA_DIR/logs/}. The {@link Topology} sets how
 * many Search and Indexing replicas run, the consumer threads of each Indexing replica and the JVM
 * heap of every service.
 */
public final class Pipeline implements AutoCloseable {

    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration INDEXING_TIMEOUT = Duration.ofMinutes(3);

    /**
     * Processes to start.
     *
     * @param searchReplicas   Search Service processes, all reading the same datamart
     * @param indexingReplicas Indexer Service processes, competing for the same queue
     * @param indexingWorkers  {@code INDEXER_WORKERS} of each Indexing replica
     * @param heap             {@code -Xmx} of every service (e.g. {@code 1g}), or {@code null} for the JVM default
     */
    public record Topology(int searchReplicas, int indexingReplicas, int indexingWorkers, String heap) {

        /** One process of each service, two consumer threads and the default heap. */
        public static final Topology DEFAULT = new Topology(1, 1, 2, null);

        /** The same topology with another {@code -Xmx}. */
        public Topology withHeap(String newHeap) {
            return new Topology(searchReplicas, indexingReplicas, indexingWorkers, newHeap);
        }
    }

    private final Path repo;
    private final Path dataDir;
    private final String gutenbergUrl;
    private final Topology topology;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Process> processes = new LinkedHashMap<>();

    private int brokerPort;
    private int ingestionPort;
    private final List<Integer> indexingPorts = new ArrayList<>();
    private final List<Integer> searchPorts = new ArrayList<>();

    /** Pipeline with {@link Topology#DEFAULT}. */
    public Pipeline(Path repo, Path dataDir, String gutenbergUrl) {
        this(repo, dataDir, gutenbergUrl, Topology.DEFAULT);
    }

    /**
     * @param repo         repository root, where {@code services/<module>/target/<module>.jar} are found
     * @param dataDir      empty directory used as {@code DATA_DIR}
     * @param gutenbergUrl {@code GUTENBERG_BASE_URL} for the Crawler Service
     * @param topology     processes to start
     */
    public Pipeline(Path repo, Path dataDir, String gutenbergUrl, Topology topology) {
        this.repo = repo;
        this.dataDir = dataDir;
        this.gutenbergUrl = gutenbergUrl;
        this.topology = topology;
    }

    public String brokerUrl() {
        return "tcp://localhost:" + brokerPort;
    }

    public String ingestionUrl() {
        return "http://localhost:" + ingestionPort;
    }

    /** URL of the first Indexing replica. */
    public String indexingUrl() {
        return indexingUrls().get(0);
    }

    /** URL of the first Search replica. */
    public String searchUrl() {
        return searchUrls().get(0);
    }

    public List<String> indexingUrls() {
        return indexingPorts.stream().map(port -> "http://localhost:" + port).toList();
    }

    public List<String> searchUrls() {
        return searchPorts.stream().map(port -> "http://localhost:" + port).toList();
    }

    public Path dataDir() {
        return dataDir;
    }

    /** Running processes by name ({@code broker}, {@code ingestion}, {@code indexing-1}, {@code search-2}, ...). */
    public Map<String, Process> processes() {
        return Map.copyOf(processes);
    }

    /** Starts every process and waits until each one accepts requests. */
    public void start() throws IOException, InterruptedException {
        Files.createDirectories(dataDir.resolve("logs"));
        brokerPort = freePort();
        ingestionPort = freePort();
        for (int i = 0; i < topology.indexingReplicas(); i++) {
            indexingPorts.add(freePort());
        }
        for (int i = 0; i < topology.searchReplicas(); i++) {
            searchPorts.add(freePort());
        }

        launch("broker", "services/broker", Map.of());
        await("the broker on port " + brokerPort, STARTUP_TIMEOUT, () -> portOpen(brokerPort));
        for (int i = 0; i < indexingPorts.size(); i++) {
            launch("indexer-" + (i + 1), "services/indexer-service", Map.of("INDEXER_PORT", String.valueOf(indexingPorts.get(i)),
                    "INDEXER_WORKERS", String.valueOf(topology.indexingWorkers())));
        }
        for (int i = 0; i < searchPorts.size(); i++) {
            launch("search-" + (i + 1), "services/search-engine-service", Map.of("SEARCH_PORT", String.valueOf(searchPorts.get(i))));
        }
        launch("crawler", "services/crawler-service", Map.of("CRAWLER_PORT", String.valueOf(ingestionPort),
                "GUTENBERG_BASE_URL", gutenbergUrl));
        List<String> urls = new ArrayList<>(indexingUrls());
        urls.addAll(searchUrls());
        urls.add(ingestionUrl());
        for (String url : urls) {
            await(url + "/health", STARTUP_TIMEOUT, () -> status("GET", url + "/health") == 200);
        }
    }

    /**
     * Ingests every book with {@code POST /ingest/{id}} and waits until the Indexer Service reports
     * all of them indexed and every Search replica lists all of them in {@code GET /search/filters}.
     *
     * @throws IllegalStateException if a book cannot be ingested
     */
    public void loadCorpus(List<Integer> bookIds) throws IOException, InterruptedException {
        for (int bookId : bookIds) {
            int status = status("POST", ingestionUrl() + "/ingest/" + bookId);
            if (status != 200) {
                throw new IllegalStateException("POST /ingest/" + bookId + " answered " + status);
            }
        }
        int expected = bookIds.size();
        await(expected + " books indexed", INDEXING_TIMEOUT,
                () -> intField(indexingUrl() + "/index/status", "books_indexed") == expected);
        for (String url : searchUrls()) {
            await(expected + " books visible to " + url, INDEXING_TIMEOUT,
                    () -> intField(url + "/search/filters", "total_books") == expected);
        }
    }

    /** Stops every process started by this pipeline, in reverse order of start. */
    @Override
    public void close() {
        List<Process> started = new ArrayList<>(processes.values());
        for (int i = started.size() - 1; i >= 0; i--) {
            Process process = started.get(i);
            process.destroy();
            try {
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
    }

    private void launch(String name, String module, Map<String, String> extraEnv) throws IOException {
        Path moduleDir = repo.resolve(module);
        Path jar = moduleDir.resolve("target").resolve(moduleDir.getFileName() + ".jar");
        if (!Files.isRegularFile(jar)) {
            throw new IOException("Missing " + jar + "; run mvn clean verify first");
        }
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (topology.heap() != null) {
            command.add("-Xmx" + topology.heap());
        }
        command.add("-jar");
        command.add(jar.toAbsolutePath().toString());
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(dataDir.resolve("logs").resolve(name + ".log").toFile());
        builder.environment().put("DATA_DIR", dataDir.toAbsolutePath().toString());
        builder.environment().put("BROKER_URL", brokerUrl());
        builder.environment().putAll(extraEnv);
        processes.put(name, builder.start());
    }

    private int status(String method, String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private int intField(String url, String field) {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return -1;
            }
            JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
            return body.has(field) ? body.get(field).getAsInt() : -1;
        } catch (IOException | RuntimeException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private void await(String what, Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            for (Map.Entry<String, Process> process : processes.entrySet()) {
                if (!process.getValue().isAlive()) {
                    throw new IllegalStateException(process.getKey() + " exited while waiting for " + what
                            + "; see " + dataDir.resolve("logs"));
                }
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Timed out waiting for " + what + "; see " + dataDir.resolve("logs"));
            }
            Thread.sleep(250);
        }
    }

    private static boolean portOpen(int port) {
        try (Socket ignored = new Socket("localhost", port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
