package com.thescratchers.searchengine.benchmarks.cluster;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local mirror of the Gutenberg books of the throughput corpus, so that the network to gutenberg.org is not
 * part of the measured ingestion. {@link #fetch} downloads each raw {@code pg{id}.txt} once, byte for byte,
 * and records or checks its SHA-256 (the checksum file is committed, the books are not), so every machine
 * serves exactly the same corpus. {@link #serve} answers {@code /cache/epub/{id}/pg{id}.txt} on every
 * interface, the path the crawlers request from {@code GUTENBERG_BASE_URL}.
 */
final class Mirror {

    private static final Pattern BOOK_PATH = Pattern.compile("/cache/epub/(\\d+)/pg(\\d+)\\.txt");

    /** Outcome of one book in {@link #fetch}. */
    enum Status { DOWNLOADED, PRESENT, MISSING, MISMATCH }

    private Mirror() {
    }

    static String fileName(int bookId) {
        return "pg" + bookId + ".txt";
    }

    /**
     * Makes {@code dir} hold every book of the list. Books already in {@code dir} are not downloaded again.
     * If {@code checksums} exists every book must match it ({@link Status#MISMATCH} otherwise); if not, it is
     * written with the books that were obtained. Waits {@code pause} between downloads to be gentle with
     * gutenberg.org.
     */
    static Map<Integer, Status> fetch(List<Integer> books, String sourceUrl, Path dir, Path checksums,
                                      Duration pause) throws IOException, InterruptedException {
        Files.createDirectories(dir);
        boolean record = !Files.exists(checksums);
        Map<String, String> expected = record ? Map.of() : readChecksums(checksums);
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        Map<Integer, Status> result = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        boolean first = true;
        for (int id : books) {
            Path file = dir.resolve(fileName(id));
            Status status = Status.PRESENT;
            if (!Files.exists(file)) {
                if (!first) {
                    Thread.sleep(pause.toMillis());
                }
                first = false;
                HttpResponse<byte[]> response = client.send(HttpRequest.newBuilder(
                                URI.create(sourceUrl + "/cache/epub/" + id + "/" + fileName(id)))
                        .timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200) {
                    result.put(id, Status.MISSING);
                    System.out.println("MISSING " + id + " (HTTP " + response.statusCode() + ")");
                    continue;
                }
                Files.write(file, response.body());
                status = Status.DOWNLOADED;
            }
            String sha = sha256(Files.readAllBytes(file));
            if (!record && !sha.equals(expected.get(fileName(id)))) {
                status = Status.MISMATCH;
            }
            lines.add(sha + "  " + fileName(id));
            result.put(id, status);
            System.out.println(status + " " + id);
        }
        if (record) {
            Files.write(checksums, lines, StandardCharsets.UTF_8);
        }
        return result;
    }

    /** {@code sha256sum} format: {@code <hex>  <file name>} per line. */
    static Map<String, String> readChecksums(Path file) throws IOException {
        Map<String, String> sums = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] parts = line.strip().split("\\s+", 2);
            if (parts.length == 2) {
                sums.put(parts[1], parts[0]);
            }
        }
        return sums;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Starts serving {@code dir} on every interface; {@code port} 0 picks a free one. Stop it when done. */
    static HttpServer serve(Path dir, int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", exchange -> handle(dir, exchange));
        // Several crawlers download at once: the default executor would serve them one by one.
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.start();
        return server;
    }

    private static void handle(Path dir, HttpExchange exchange) throws IOException {
        Matcher matcher = BOOK_PATH.matcher(exchange.getRequestURI().getPath());
        Path file = matcher.matches() && matcher.group(1).equals(matcher.group(2))
                ? dir.resolve("pg" + matcher.group(1) + ".txt") : null;
        if (file == null || !Files.isRegularFile(file)) {
            exchange.sendResponseHeaders(404, -1);
        } else {
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            exchange.sendResponseHeaders(200, Files.size(file));
            try (OutputStream out = exchange.getResponseBody()) {
                Files.copy(file, out);
            }
        }
        exchange.close();
    }
}
