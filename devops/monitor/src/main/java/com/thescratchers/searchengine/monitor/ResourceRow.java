package com.thescratchers.searchengine.monitor;

import java.util.Locale;

/**
 * One row of {@code resources-<node>.csv}: what one process, container or the whole node used
 * during the interval that ends at {@code timeMs}.
 *
 * <ul>
 *   <li>{@code scope} {@code process}: the processes of one container with the same name (Nginx
 *       has several workers), {@code pids} of them; no network, which Linux counts per container.</li>
 *   <li>{@code scope} {@code container}: the sum of its processes, and the network of the container.</li>
 *   <li>{@code scope} {@code node}: the whole node, including what no container uses; {@code mem_mb}
 *       is the memory in use (total minus available), the network counts the interfaces that
 *       leave the node, and {@code pids} is 0.</li>
 * </ul>
 *
 * <p>{@code cpu_percent}: 100 is one fully busy core. {@code net_*_kb}: KiB received and sent during
 * the interval. A value that cannot be measured yet (a process or container that appeared during
 * the interval) is left empty.
 */
record ResourceRow(long timeMs, double elapsedS, double intervalS, String node, String scope,
                   String container, String process, int pids, double cpuPercent, double memMb,
                   double netRxKb, double netTxKb) {

    static final String HEADER =
            "time_ms,elapsed_s,interval_s,node,scope,container,process,pids,cpu_percent,mem_mb,net_rx_kb,net_tx_kb";

    String csv() {
        return String.format(Locale.ROOT, "%d,%.3f,%.3f,%s,%s,%s,%s,%d,%s,%s,%s,%s", timeMs, elapsedS,
                intervalS, node, scope, container, process, pids, number(cpuPercent), number(memMb),
                number(netRxKb), number(netTxKb));
    }

    /** Parses a line written by {@link #csv()}. */
    static ResourceRow parse(String line) {
        String[] f = line.split(",", -1);
        if (f.length != 12) {
            throw new IllegalArgumentException("expected 12 columns: " + line);
        }
        return new ResourceRow(Long.parseLong(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2]),
                f[3], f[4], f[5], f[6], Integer.parseInt(f[7]), value(f[8]), value(f[9]), value(f[10]),
                value(f[11]));
    }

    private static String number(double value) {
        return Double.isNaN(value) ? "" : String.format(Locale.ROOT, "%.1f", value);
    }

    private static double value(String field) {
        return field.isEmpty() ? Double.NaN : Double.parseDouble(field);
    }
}
