package com.thescratchers.searchengine.monitor;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Resource monitor of one cluster node (devops/monitor/README.md).
 *
 * <p>Samples {@code /proc} of the node every interval and writes, under {@code <out>/<run>/}:
 * <ul>
 *   <li>{@code resources-<node>.csv}: CPU and memory of every process of every container, the
 *       network of every container and the totals of the node (see {@link ResourceRow});</li>
 *   <li>{@code resources-summary-<node>.csv}: their mean, p95 and maximum, written when the monitor
 *       is stopped (SIGTERM, as {@code docker stop} sends);</li>
 *   <li>{@code monitor-<node>.txt}: settings of the run and the node's processors, memory and kernel.</li>
 * </ul>
 *
 * <pre>
 *   java -jar node-monitor.jar --node n1 [--run ID] [--out DIR] [--interval S] [--proc DIR] [--docker SOCKET]
 *   java -jar node-monitor.jar summarize resources-n1.csv [--from TIME_MS] [--to TIME_MS]
 * </pre>
 */
public final class NodeMonitor {

    private static final DateTimeFormatter RUN_ID =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Sampler sampler;
    private final long intervalMs;
    private final Path csv;
    private final Path summaryFile;
    private final Summary summary = new Summary();
    private volatile boolean running = true;

    NodeMonitor(Sampler sampler, long intervalMs, Path csv, Path summaryFile) {
        this.sampler = sampler;
        this.intervalMs = intervalMs;
        this.csv = csv;
        this.summaryFile = summaryFile;
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("summarize")) {
            summarize(args);
            return;
        }
        Map<String, String> options = options(args, 0,
                List.of("--node", "--run", "--out", "--interval", "--proc", "--docker"));
        String node = options.get("--node");
        if (node == null || !node.matches("[A-Za-z0-9_.-]+")) {
            usage("--node is required (e.g. n1)");
        }
        String run = options.getOrDefault("--run", RUN_ID.format(Instant.now()) + "_resources");
        if (!run.matches("[A-Za-z0-9_.-]+")) {
            usage("--run may only hold letters, digits, '.', '_' and '-'");
        }
        double intervalS = Double.parseDouble(options.getOrDefault("--interval", "1"));
        if (intervalS < 0.1) {
            usage("--interval must be at least 0.1 s");
        }
        Path dir = Path.of(options.getOrDefault("--out", "benchmarks/results")).resolve(run);
        ProcFs proc = new ProcFs(Path.of(options.getOrDefault("--proc", "/proc")));
        Function<String, String> names =
                new DockerContainers(Path.of(options.getOrDefault("--docker", "/var/run/docker.sock")));

        Files.createDirectories(dir);
        writeSettings(dir.resolve("monitor-" + node + ".txt"), run, node, intervalS, proc);
        NodeMonitor monitor = new NodeMonitor(new Sampler(proc, names, node), Math.round(intervalS * 1000),
                dir.resolve("resources-" + node + ".csv"), dir.resolve("resources-summary-" + node + ".csv"));
        Thread loop = new Thread(monitor::runLoop, "monitor");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // No interrupt: it would close the CSV file if it came during a write. The loop sees the
            // flag after its current sleep, at most one interval later.
            monitor.running = false;
            try {
                loop.join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "monitor-stop"));
        System.out.println("[monitor] node " + node + ", run " + run + ", every " + intervalS + " s, into " + dir);
        loop.start();
        loop.join();
    }

    /** Samples until stopped, then writes the summary. */
    void runLoop() {
        try (BufferedWriter out = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
            out.write(ResourceRow.HEADER);
            out.write('\n');
            out.flush();
            long next = System.nanoTime();
            while (running) {
                List<ResourceRow> rows;
                try {
                    rows = sampler.sample(System.currentTimeMillis(), System.nanoTime());
                } catch (IOException | RuntimeException e) {
                    System.err.println("[monitor] skipped a reading: " + e);
                    rows = List.of();
                }
                for (ResourceRow row : rows) {
                    out.write(row.csv());
                    out.write('\n');
                    summary.add(row);
                }
                out.flush();
                next += intervalMs * 1_000_000L;
                long wait = (next - System.nanoTime()) / 1_000_000L;
                if (wait > 0) {
                    try {
                        Thread.sleep(wait);
                    } catch (InterruptedException e) {
                        break;
                    }
                } else {
                    next = System.nanoTime(); // A slow reading: start the next interval now.
                }
            }
        } catch (IOException e) {
            System.err.println("[monitor] stopped: " + e.getMessage());
        }
        try {
            summary.write(summaryFile);
            System.out.println("[monitor] wrote " + csv + " and " + summaryFile);
        } catch (IOException e) {
            System.err.println("[monitor] cannot write " + summaryFile + ": " + e.getMessage());
        }
        giveToOwner(csv.getParent());
    }

    /**
     * The container writes as root; on a Linux node monitor-up passes the user's {@code uid:gid} in
     * {@code OWNER}, and the results are handed back to that user so they can be moved or deleted.
     */
    private static void giveToOwner(Path dir) {
        String owner = System.getenv("OWNER");
        if (owner == null || !owner.matches("\\d+:\\d+")) {
            return;
        }
        try {
            Process chown = new ProcessBuilder("chown", "-R", owner, dir.toString()).inheritIO().start();
            chown.waitFor();
        } catch (IOException e) {
            System.err.println("[monitor] cannot give " + dir + " to " + owner + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void summarize(String[] args) throws IOException {
        if (args.length < 2 || args[1].startsWith("--")) {
            usage("summarize needs the resources file");
        }
        Map<String, String> options = options(args, 2, List.of("--from", "--to"));
        long from = Long.parseLong(options.getOrDefault("--from", Long.toString(Long.MIN_VALUE)));
        long to = Long.parseLong(options.getOrDefault("--to", Long.toString(Long.MAX_VALUE)));
        Summary summary = Summary.of(Path.of(args[1]), from, to);
        System.out.println(Summary.HEADER);
        summary.rows().forEach(System.out::println);
    }

    private static void writeSettings(Path file, String run, String node, double intervalS, ProcFs proc)
            throws IOException {
        ProcFs.HostInfo host = proc.host();
        List<String> lines = new ArrayList<>();
        lines.add("run: " + run);
        lines.add("node: " + node);
        lines.add("started_utc: " + Instant.now());
        lines.add("interval_s: " + intervalS);
        lines.add("commit: " + System.getenv().getOrDefault("GIT_COMMIT", "unknown"));
        lines.add("logical_processors: " + host.cores());
        lines.add("memory_total_mb: " + host.memTotalKb() / 1024);
        lines.add("kernel: " + proc.kernel());
        lines.add("clock_ticks_per_second: " + ProcFs.TICKS_PER_SECOND);
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static Map<String, String> options(String[] args, int start, List<String> known) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = start; i < args.length; i += 2) {
            if (!known.contains(args[i]) || i + 1 >= args.length) {
                usage("unknown option or missing value: " + args[i]);
            }
            options.put(args[i], args[i + 1]);
        }
        return options;
    }

    private static void usage(String problem) {
        System.err.println(problem);
        System.err.println("Usage: java -jar node-monitor.jar --node n1 [--run ID] [--out DIR] [--interval S]"
                + " [--proc DIR] [--docker SOCKET]");
        System.err.println("       java -jar node-monitor.jar summarize resources-n1.csv [--from TIME_MS] [--to TIME_MS]");
        System.exit(2);
    }
}
