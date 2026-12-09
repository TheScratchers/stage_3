package com.thescratchers.searchengine.monitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Aggregates the rows of {@code resources-<node>.csv} into {@code resources-summary-<node>.csv}: one
 * row per process, container and node, over the whole run or over a time window (for example the
 * measurement window of a benchmark, without its warm-up).
 *
 * <p>{@code cpu_p95_percent} uses the nearest-rank method, as the load client does for latency.
 * {@code net_*_mb} are the totals of the window and {@code duration_s} the time the rows cover.
 */
final class Summary {

    static final String HEADER = "node,scope,container,process,samples,duration_s,cpu_mean_percent,"
            + "cpu_p95_percent,cpu_max_percent,mem_mean_mb,mem_max_mb,net_rx_mb,net_tx_mb";

    private final Map<String, Series> series = new LinkedHashMap<>();

    private static final class Series {
        final ResourceRow first;
        final List<Double> cpu = new ArrayList<>();
        double durationS;
        double memSum;
        double memMax;
        int samples;
        double rxKb;
        double txKb;
        boolean hasNet;

        Series(ResourceRow first) {
            this.first = first;
        }
    }

    /** Adds one row; rows of the same node, scope, container and process form one series. */
    void add(ResourceRow row) {
        String key = String.join("\0", row.node(), row.scope(), row.container(), row.process());
        Series s = series.computeIfAbsent(key, k -> new Series(row));
        s.samples++;
        s.durationS += row.intervalS();
        if (!Double.isNaN(row.cpuPercent())) {
            s.cpu.add(row.cpuPercent());
        }
        s.memSum += row.memMb();
        s.memMax = Math.max(s.memMax, row.memMb());
        if (!Double.isNaN(row.netRxKb())) {
            s.rxKb += row.netRxKb();
            s.txKb += row.netTxKb();
            s.hasNet = true;
        }
    }

    /**
     * The summary rows, without the header: by node, then by container with its processes before
     * it, and each node's own row after its containers.
     */
    List<String> rows() {
        List<Series> ordered = new ArrayList<>(series.values());
        ordered.sort(Comparator.comparing((Series s) -> s.first.node())
                .thenComparing(s -> s.first.scope().equals("node"))
                .thenComparing(s -> s.first.container())
                .thenComparing(s -> s.first.scope().equals("container"))
                .thenComparing(s -> s.first.process()));
        List<String> rows = new ArrayList<>();
        for (Series s : ordered) {
            List<Double> cpu = new ArrayList<>(s.cpu);
            Collections.sort(cpu);
            double mean = cpu.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
            double p95 = cpu.isEmpty() ? Double.NaN : cpu.get((int) Math.ceil(0.95 * cpu.size()) - 1);
            double max = cpu.isEmpty() ? Double.NaN : cpu.get(cpu.size() - 1);
            ResourceRow r = s.first;
            rows.add(String.format(Locale.ROOT, "%s,%s,%s,%s,%d,%.1f,%s,%s,%s,%s,%s,%s,%s", r.node(), r.scope(),
                    r.container(), r.process(), s.samples, s.durationS, number(mean), number(p95), number(max),
                    number(s.memSum / s.samples), number(s.memMax),
                    s.hasNet ? number(s.rxKb / 1024.0) : "", s.hasNet ? number(s.txKb / 1024.0) : ""));
        }
        return rows;
    }

    /**
     * Summary of the rows of {@code csv} whose interval ends within [{@code fromMs}, {@code toMs}]
     * ({@code time_ms}).
     */
    static Summary of(Path csv, long fromMs, long toMs) throws IOException {
        Summary summary = new Summary();
        List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        if (lines.isEmpty() || !lines.get(0).equals(ResourceRow.HEADER)) {
            throw new IOException(csv + " is not a resources file: its header must be " + ResourceRow.HEADER);
        }
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            ResourceRow row = ResourceRow.parse(line);
            if (row.timeMs() >= fromMs && row.timeMs() <= toMs) {
                summary.add(row);
            }
        }
        return summary;
    }

    /** Writes the header and the rows to {@code out}. */
    void write(Path out) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        lines.addAll(rows());
        Files.write(out, lines, StandardCharsets.UTF_8);
    }

    private static String number(double value) {
        return Double.isNaN(value) ? "" : String.format(Locale.ROOT, "%.1f", value);
    }
}
