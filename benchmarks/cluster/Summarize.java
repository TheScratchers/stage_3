import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Side-by-side table of the paired benchmark runs (run-pair.sh) for the report: for every configuration
 * and design, the median of the repetitions with its range, and the median of the B/A ratio of each pair
 * (same configuration and repetition), which cancels what both designs of a pair share.
 *
 * <pre>java benchmarks/cluster/Summarize.java [results dir, default benchmarks/results] [run id filter, a regex]</pre>
 * For example {@code java benchmarks/cluster/Summarize.java benchmarks/results '^20261213-'}. Prints Markdown and
 * the run ids used. Reads ingest-index/ingest-index-summary.csv, load-indexing/summary.csv, load-rest/summary.csv,
 * freshness/freshness-summary.csv and resources-summary-*.csv of every run.
 */
public class Summarize {

    private static final Pattern RUN = Pattern.compile("(\\d{8}-\\d{4})_design-([ab])_(.+)_r(\\d+)");

    record Run(String id, String design, String config, int rep, Path dir) {}

    record Metric(String name, String unit, Function<Run, Double> value) {}

    public static void main(String[] args) throws IOException {
        Path root = Path.of(args.length > 0 ? args[0] : "benchmarks/results");
        Pattern filter = Pattern.compile(args.length > 1 ? args[1] : ".*");
        List<Run> runs = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path d : dirs.sorted().toList()) {
                Matcher m = RUN.matcher(d.getFileName().toString());
                if (m.matches() && filter.matcher(m.group()).find()
                        && Files.exists(d.resolve("ingest-index/ingest-index-summary.csv"))) {
                    runs.add(new Run(m.group(), m.group(2), m.group(3), Integer.parseInt(m.group(4)), d));
                }
            }
        }
        List<Metric> metrics = List.of(
                new Metric("Ingestion and indexing", "books/s", r -> csv(r, "ingest-index/ingest-index-summary.csv", null, 4)),
                new Metric("Search during indexing, 8 clients", "req/s", r -> csv(r, "load-indexing/summary.csv", "8", 3)),
                new Metric("Search during indexing, 8 clients, p95", "ms", r -> csv(r, "load-indexing/summary.csv", "8", 6)),
                new Metric("Search at rest, 1 client, p95", "ms", r -> csv(r, "load-rest/summary.csv", "1", 6)),
                new Metric("Search at rest, 8 clients", "req/s", r -> csv(r, "load-rest/summary.csv", "8", 3)),
                new Metric("Search at rest, 8 clients, p95", "ms", r -> csv(r, "load-rest/summary.csv", "8", 6)),
                new Metric("Search at rest, 32 clients", "req/s", r -> csv(r, "load-rest/summary.csv", "32", 3)),
                new Metric("Search at rest, 32 clients, mean", "ms", r -> csv(r, "load-rest/summary.csv", "32", 4)),
                new Metric("Search at rest, 32 clients, p95", "ms", r -> csv(r, "load-rest/summary.csv", "32", 6)),
                new Metric("Search at rest, 32 clients, max", "ms", r -> csv(r, "load-rest/summary.csv", "32", 8)),
                new Metric("Search errors (all levels)", "requests", Summarize::errors),
                new Metric("Freshness, p50", "ms", r -> csv(r, "freshness/freshness-summary.csv", "all", 3)),
                new Metric("Freshness, max", "ms", r -> csv(r, "freshness/freshness-summary.csv", "all", 5)),
                new Metric("Memory of the workers, peak sum", "MB", r -> memory(r, true)),
                new Metric("Memory of all containers, peak sum", "MB", r -> memory(r, false)));

        Map<String, List<Run>> byConfig = new TreeMap<>((x, y) -> order(x) - order(y) != 0 ? order(x) - order(y) : x.compareTo(y));
        for (Run r : runs) byConfig.computeIfAbsent(r.config, k -> new ArrayList<>()).add(r);

        for (Map.Entry<String, List<Run>> e : byConfig.entrySet()) {
            List<Run> a = e.getValue().stream().filter(r -> r.design.equals("a")).toList();
            List<Run> b = e.getValue().stream().filter(r -> r.design.equals("b")).toList();
            System.out.printf("%n#### %s (A: %d runs, B: %d runs)%n%n", e.getKey(), a.size(), b.size());
            System.out.println("| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |");
            System.out.println("|---|---|---|---|---|");
            for (Metric m : metrics) {
                List<Double> ratios = new ArrayList<>();
                for (Run ra : a) {
                    b.stream().filter(rb -> rb.rep == ra.rep).findFirst().ifPresent(rb -> {
                        Double va = m.value.apply(ra), vb = m.value.apply(rb);
                        if (va != null && vb != null && va != 0) ratios.add(vb / va);
                    });
                }
                System.out.printf("| %s | %s | %s | %s | %s |%n", m.name, m.unit, stats(a, m), stats(b, m),
                        ratios.isEmpty() ? "-" : fmt(median(ratios)) + "x");
            }
            System.out.println();
            for (Run r : e.getValue()) System.out.println("- r" + r.rep + " " + r.design.toUpperCase() + ": `" + r.id + "`");
        }
    }

    private static int order(String config) {
        return switch (config) {
            case "1node" -> 0; case "1node-2w" -> 1; case "1node-3w" -> 2;
            case "2nodes" -> 3; case "3nodes" -> 4; case "3nodes-2w" -> 5; default -> 9;
        };
    }

    private static String stats(List<Run> runs, Metric m) {
        List<Double> v = new ArrayList<>();
        for (Run r : runs) { Double x = m.value.apply(r); if (x != null) v.add(x); }
        if (v.isEmpty()) return "-";
        v.sort(Double::compare);
        return v.size() == 1 ? fmt(v.get(0)) : fmt(median(v)) + " [" + fmt(v.get(0)) + "-" + fmt(v.get(v.size() - 1)) + "]";
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v); s.sort(Double::compare);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    private static String fmt(double x) {
        return Math.abs(x) >= 100 ? String.format(java.util.Locale.ROOT, "%.0f", x) : Math.abs(x) >= 10 ? String.format(java.util.Locale.ROOT, "%.1f", x) : String.format(java.util.Locale.ROOT, "%.2f", x);
    }

    private static List<String[]> rows(Run r, String file) {
        try {
            return Files.readAllLines(r.dir.resolve(file)).stream().skip(1).filter(l -> !l.isBlank())
                    .map(l -> l.strip().split(",", -1)).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Column {@code col} of the row whose first column is {@code key}, or of the last row when key is null. */
    private static Double csv(Run r, String file, String key, int col) {
        List<String[]> rows = rows(r, file);
        String[] row = null;
        for (String[] x : rows) if (key == null || x[0].equals(key)) row = x;
        if (row == null || row.length <= col || row[col].isEmpty()) return null;
        return Double.parseDouble(row[col]);
    }

    private static Double errors(Run r) {
        double sum = 0;
        for (String[] x : rows(r, "load-rest/summary.csv")) sum += Double.parseDouble(x[2]);
        return sum;
    }

    /** Sum of the peak memory of the worker containers, or of every container but the monitor. */
    private static Double memory(Run r, boolean workersOnly) {
        double sum = 0; boolean any = false;
        try (Stream<Path> files = Files.list(r.dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().startsWith("resources-summary-")).toList()) {
                for (String l : Files.readAllLines(f)) {
                    String[] x = l.split(",", -1);
                    if (x.length < 11 || !x[1].equals("container") || x[2].startsWith("ts-monitor")) continue;
                    if (workersOnly && !x[2].endsWith("-worker-1")) continue;
                    sum += Double.parseDouble(x[10]); any = true;
                }
            }
        } catch (IOException e) {
            return null;
        }
        return any ? sum : null;
    }
}
