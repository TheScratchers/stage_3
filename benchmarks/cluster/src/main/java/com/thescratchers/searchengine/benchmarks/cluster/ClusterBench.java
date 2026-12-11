package com.thescratchers.searchengine.benchmarks.cluster;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Measurements of the paired design A/B benchmark (task M5) against a running cluster. Search load is
 * measured with {@code load-client}; resource use with {@code devops/monitor}.
 *
 * <pre>
 * java -jar benchmarks/cluster/target/cluster-bench.jar ingest-index --crawlers http://n1:7001,http://n2:7001
 *     --indexers http://n1:7002,http://n2:7002 --count sum|max [--searches http://n1:7003,http://n2:7003]
 *     [--books FILE] [--timeout-s 1800] --out DIR
 * java -jar ... freshness --indexer http://n1:7002 --searches http://n1:7003,http://n2:7003
 *     [--books samples/books.txt] [--timeout-s 30] --out DIR
 * java -jar ... equivalence capture --gateway http://n1/api [--cases FILE] --out DIR/equivalence-a.tsv
 * java -jar ... equivalence compare DIR_A/equivalence-a.tsv DIR_B/equivalence-b.tsv
 * java -jar ... mirror fetch --books samples/bench-books.txt --dir MIRROR [--checksums samples/bench-books.sha256]
 *     [--source https://www.gutenberg.org] [--pause-ms 1000]
 * java -jar ... mirror serve --dir MIRROR [--port 8080]
 * java -jar ... discover --consul http://localhost:8500 --service search --tag design-a [--expect 3]
 * </pre>
 * {@code --count} is {@code sum} in design A and {@code max} in design B ({@link IngestIndex}). Exit code
 * 0 only if every completion point was reached, every instance served every update and the captures match.
 */
public final class ClusterBench {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private ClusterBench() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 4 && args[0].equals("equivalence") && args[1].equals("compare")) {
            List<String> differ = Equivalence.differences(Equivalence.read(Path.of(args[2])),
                    Equivalence.read(Path.of(args[3])));
            differ.forEach(name -> System.out.println("DIFFERS " + name));
            System.out.println(differ.isEmpty() ? "EQUIVALENT" : "NOT EQUIVALENT (" + differ.size() + ")");
            System.exit(differ.isEmpty() ? 0 : 1);
        }
        Map<String, String> options = args.length == 0 ? Map.of()
                : options(List.of(args).subList(twoWords(args[0]) ? 2 : 1, args.length));
        Http http = new Http(REQUEST_TIMEOUT);
        String command = args.length == 0 ? "" : twoWords(args[0]) && args.length > 1
                ? args[0] + " " + args[1] : args[0];
        switch (command) {
            case "ingest-index" -> {
                List<String> searches = options.containsKey("searches") ? list(options, "searches") : List.of();
                IngestIndex.Result result = new IngestIndex(http, Duration.ofMillis(200),
                        Duration.ofSeconds(Long.parseLong(options.getOrDefault("timeout-s", "1800"))))
                        .run(books(options), list(options, "crawlers"), list(options, "indexers"),
                                IngestIndex.Count.valueOf(required(options, "count").toUpperCase()), searches);
                Path out = out(options);
                Files.write(out.resolve("ingest-index-progress.csv"), IngestIndex.progressCsv(result));
                write(out.resolve("ingest-index-summary.csv"), result.summary());
                System.exit((searches.isEmpty() ? result.indexedMillis() : result.visibleMillis()) >= 0 ? 0 : 1);
            }
            case "freshness" -> {
                List<Freshness.Sample> samples = new Freshness(http, Duration.ofMillis(20),
                        Duration.ofSeconds(Long.parseLong(options.getOrDefault("timeout-s", "30"))))
                        .run(books(options), required(options, "indexer"), list(options, "searches"));
                Path out = out(options);
                Files.write(out.resolve("freshness.csv"), Freshness.csv(samples));
                write(out.resolve("freshness-summary.csv"), Freshness.summary(samples));
                System.exit(Freshness.anyNotSeen(samples) ? 1 : 0);
            }
            case "equivalence capture" -> {
                Path file = Path.of(required(options, "out"));
                Files.createDirectories(file.toAbsolutePath().getParent());
                Equivalence.write(Equivalence.capture(http, required(options, "gateway"),
                        Path.of(options.getOrDefault("cases", "devops/integration-test/cases/corpus-search.json"))), file);
                System.out.println("Captured " + file);
            }
            case "mirror fetch" -> {
                Map<Integer, Mirror.Status> result = Mirror.fetch(books(options),
                        options.getOrDefault("source", "https://www.gutenberg.org"), Path.of(required(options, "dir")),
                        Path.of(options.getOrDefault("checksums", "samples/bench-books.sha256")),
                        Duration.ofMillis(Long.parseLong(options.getOrDefault("pause-ms", "1000"))));
                long failed = result.values().stream()
                        .filter(status -> status == Mirror.Status.MISSING || status == Mirror.Status.MISMATCH).count();
                System.out.println(failed == 0 ? "MIRROR OK (" + result.size() + " books)" : "MIRROR FAILED (" + failed + ")");
                System.exit(failed == 0 ? 0 : 1);
            }
            case "mirror serve" -> {
                Mirror.serve(Path.of(required(options, "dir")), Integer.parseInt(options.getOrDefault("port", "8080")));
                System.out.println("Serving " + options.get("dir") + " on port " + options.getOrDefault("port", "8080")
                        + " (Ctrl+C to stop)");
            }
            case "discover" -> {
                List<String> urls = Discovery.instances(http, required(options, "consul"),
                        required(options, "service"), required(options, "tag"));
                System.out.println(String.join(",", urls));
                String expect = options.get("expect");
                if (expect != null && urls.size() != Integer.parseInt(expect)) {
                    System.err.println(options.get("service") + ": " + urls.size() + " ready instances, expected " + expect);
                    System.exit(1);
                }
            }
            default -> {
                System.err.println("Usage: cluster-bench.jar ingest-index|freshness|equivalence capture|equivalence compare"
                        + "|mirror fetch|mirror serve|discover"
                        + " [--option value ...] (see the class comment of ClusterBench)");
                System.exit(2);
            }
        }
    }

    /** Commands written as two words: {@code equivalence capture}, {@code mirror serve}... */
    private static boolean twoWords(String first) {
        return first.equals("equivalence") || first.equals("mirror");
    }

    /** Writes the lines and prints them. */
    private static void write(Path file, List<String> lines) throws IOException {
        Files.write(file, lines, StandardCharsets.UTF_8);
        lines.forEach(System.out::println);
    }

    private static Path out(Map<String, String> options) throws IOException {
        return Files.createDirectories(Path.of(required(options, "out")));
    }

    private static List<String> list(Map<String, String> options, String name) {
        return List.of(required(options, name).replaceAll("/+(,|$)", "$1").split(","));
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null) {
            throw new IllegalArgumentException("Missing --" + name);
        }
        return value;
    }

    /** Book ids of a list file, one per line; '#' starts a comment line (the format of samples/books.txt). */
    static List<Integer> books(Map<String, String> options) throws IOException {
        List<Integer> ids = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(options.getOrDefault("books", "samples/books.txt")))) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                ids.add(Integer.parseInt(trimmed));
            }
        }
        return ids;
    }

    /** {@code --name value} pairs. */
    private static Map<String, String> options(List<String> args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i + 1 < args.size(); i += 2) {
            if (!args.get(i).startsWith("--")) {
                throw new IllegalArgumentException("Expected --option, got " + args.get(i));
            }
            options.put(args.get(i).substring(2), args.get(i + 1));
        }
        return options;
    }
}
