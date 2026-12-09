package com.thescratchers.searchengine.monitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the Linux {@code /proc} file system of the node: CPU time, resident memory, command line and
 * container of every process, the network counters of a process's network namespace, and the CPU,
 * memory and network totals of the node.
 *
 * <p>The monitor container runs with the node's process namespace ({@code --pid host}), so its
 * {@code /proc} lists every process of the node, including those of the other containers. The root
 * is configurable so that tests can use a directory with the same layout.
 */
final class ProcFs {

    /**
     * Clock ticks per second of the CPU times in {@code /proc} ({@code USER_HZ}, what
     * {@code getconf CLK_TCK} prints). It is 100 on every Linux architecture the cluster runs on.
     */
    static final long TICKS_PER_SECOND = 100;

    private static final Pattern CONTAINER_ID = Pattern.compile("[0-9a-f]{64}");

    private final Path root;

    ProcFs(Path root) {
        this.root = root;
    }

    /** One process: CPU time used so far, resident memory, display name and container. */
    record ProcessInfo(long pid, long cpuTicks, long rssKb, String name, String containerId) {
    }

    /** Cumulative CPU ticks of the node: all of them and those not spent idle. */
    record CpuTicks(long total, long busy) {
    }

    /** Totals of the node at one instant. */
    record HostInfo(CpuTicks cpu, int cores, long memTotalKb, long memAvailableKb, NetBytes net) {
    }

    /** Cumulative bytes received and sent. */
    record NetBytes(long rx, long tx) {
    }

    /** Process ids present now, in ascending order. */
    List<Long> pids() throws IOException {
        List<Long> pids = new ArrayList<>();
        try (Stream<Path> entries = Files.list(root)) {
            entries.map(p -> p.getFileName().toString())
                    .filter(name -> name.chars().allMatch(Character::isDigit))
                    .forEach(name -> pids.add(Long.parseLong(name)));
        }
        pids.sort(null);
        return pids;
    }

    /**
     * The process {@code pid}, or empty if it is not in a container (kernel threads and processes of
     * the node itself) or ended while it was being read.
     */
    Optional<ProcessInfo> process(long pid) {
        Path dir = root.resolve(Long.toString(pid));
        try {
            Optional<String> container = containerId(read(dir.resolve("cgroup")));
            if (container.isEmpty()) {
                return Optional.empty();
            }
            long ticks = cpuTicks(read(dir.resolve("stat")));
            long rss = rssKb(read(dir.resolve("status")));
            String name = ProcessNames.of(read(dir.resolve("cmdline")), read(dir.resolve("comm")).strip());
            return Optional.of(new ProcessInfo(pid, ticks, rss, name, container.get()));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Network counters of the namespace of {@code pid}, that is, of its container, without the
     * loopback interface; empty if the process ended.
     */
    Optional<NetBytes> containerNet(long pid) {
        try {
            return Optional.of(netBytes(read(root.resolve(Long.toString(pid)).resolve("net/dev")),
                    iface -> !iface.equals("lo")));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Totals of the node. Its network counts only the interfaces that leave the node, not the
     * loopback nor Docker's bridges and virtual pairs, whose traffic would otherwise be counted twice.
     */
    HostInfo host() throws IOException {
        String stat = read(root.resolve("stat"));
        String meminfo = read(root.resolve("meminfo"));
        NetBytes net = netBytes(read(root.resolve("1/net/dev")), ProcFs::isExternalInterface);
        return new HostInfo(cpuTicksOfNode(stat), cores(stat), meminfoKb(meminfo, "MemTotal"),
                meminfoKb(meminfo, "MemAvailable"), net);
    }

    /** First line of {@code /proc/version}, or {@code unknown}. */
    String kernel() {
        try {
            return read(root.resolve("version")).lines().findFirst().orElse("unknown").strip();
        } catch (IOException e) {
            return "unknown";
        }
    }

    static boolean isExternalInterface(String iface) {
        return !iface.equals("lo") && !iface.startsWith("docker") && !iface.startsWith("veth")
                && !iface.startsWith("br-");
    }

    /**
     * User plus system CPU ticks of a process from {@code /proc/<pid>/stat}. The command name, the
     * second field, is in parentheses and may hold spaces, so fields are counted after the last
     * {@code ')'}: there {@code utime} and {@code stime} (fields 14 and 15) are the 12th and 13th.
     */
    static long cpuTicks(String stat) {
        String[] fields = stat.substring(stat.lastIndexOf(')') + 1).strip().split("\\s+");
        return Long.parseLong(fields[11]) + Long.parseLong(fields[12]);
    }

    /** {@code VmRSS} of {@code /proc/<pid>/status} in KiB; 0 when absent (a process that is ending). */
    static long rssKb(String status) {
        return status.lines()
                .filter(line -> line.startsWith("VmRSS:"))
                .map(line -> Long.parseLong(line.replaceAll("\\D", "")))
                .findFirst()
                .orElse(0L);
    }

    /**
     * The Docker container id found in {@code /proc/<pid>/cgroup}, under either cgroup driver
     * ({@code /docker/<id>} or {@code docker-<id>.scope}).
     */
    static Optional<String> containerId(String cgroup) {
        Matcher m = CONTAINER_ID.matcher(cgroup);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    /** Sum of the received and sent bytes of the interfaces accepted by {@code include}. */
    static NetBytes netBytes(String netDev, Predicate<String> include) {
        long rx = 0;
        long tx = 0;
        for (String line : netDev.lines().toList()) {
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String iface = line.substring(0, colon).strip();
            if (!include.test(iface)) {
                continue;
            }
            String[] fields = line.substring(colon + 1).strip().split("\\s+");
            rx += Long.parseLong(fields[0]);
            tx += Long.parseLong(fields[8]);
        }
        return new NetBytes(rx, tx);
    }

    /** The aggregate {@code cpu} line of {@code /proc/stat}; idle and iowait are not busy time. */
    static CpuTicks cpuTicksOfNode(String stat) {
        String line = stat.lines().filter(l -> l.startsWith("cpu ")).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no cpu line in /proc/stat"));
        String[] fields = line.substring(3).strip().split("\\s+");
        long total = 0;
        // user nice system idle iowait irq softirq steal; guest time is already inside user and nice.
        for (int i = 0; i < Math.min(fields.length, 8); i++) {
            total += Long.parseLong(fields[i]);
        }
        long idle = Long.parseLong(fields[3]) + (fields.length > 4 ? Long.parseLong(fields[4]) : 0);
        return new CpuTicks(total, total - idle);
    }

    /** Number of {@code cpuN} lines of {@code /proc/stat}: the logical processors of the node. */
    static int cores(String stat) {
        return (int) stat.lines().filter(l -> l.matches("cpu\\d+\\s.*")).count();
    }

    /** A field of {@code /proc/meminfo}, in KiB. */
    static long meminfoKb(String meminfo, String field) {
        return meminfo.lines()
                .filter(line -> line.startsWith(field + ":"))
                .map(line -> Long.parseLong(line.replaceAll("\\D", "")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no " + field + " in /proc/meminfo"));
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
