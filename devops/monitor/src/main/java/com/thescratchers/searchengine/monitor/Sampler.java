package com.thescratchers.searchengine.monitor;

import com.thescratchers.searchengine.monitor.ProcFs.CpuTicks;
import com.thescratchers.searchengine.monitor.ProcFs.HostInfo;
import com.thescratchers.searchengine.monitor.ProcFs.NetBytes;
import com.thescratchers.searchengine.monitor.ProcFs.ProcessInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Turns two consecutive readings of {@code /proc} into the {@link ResourceRow}s of the interval
 * between them. CPU and network counters are cumulative, so each row is the difference from the
 * previous reading; memory is the value at the end of the interval.
 *
 * <p>A process that appears during the interval has its memory counted but not its CPU, which is
 * only known from its next reading; the same holds for the network of a new container (a restart
 * starts its counters from zero).
 */
final class Sampler {

    private static final double KIB = 1024.0;

    private final ProcFs proc;
    private final Function<String, String> containerNames;
    private final String node;

    private long startNanos = -1;
    private long lastNanos;
    private CpuTicks lastCpu;
    private NetBytes lastHostNet;
    private Map<Long, Long> lastTicks = new HashMap<>();
    private Map<String, NetBytes> lastNet = new HashMap<>();

    /**
     * @param containerNames container id → name, see {@link DockerContainers}
     */
    Sampler(ProcFs proc, Function<String, String> containerNames, String node) {
        this.proc = proc;
        this.containerNames = containerNames;
        this.node = node;
    }

    /** Processes with the same name in one container. */
    private static final class Group {
        int pids;
        long ticks;
        boolean cpuKnown;
        long rssKb;
    }

    /** Everything measured of one container in this reading. */
    private static final class Container {
        final String id;
        final TreeMap<String, Group> processes = new TreeMap<>();
        long firstPid = -1;

        Container(String id) {
            this.id = id;
        }
    }

    /**
     * Reads {@code /proc} at {@code timeMs} (wall clock, for the CSV) and {@code nanos} (monotonic,
     * for the interval). The first call only takes the starting point and returns no rows.
     */
    List<ResourceRow> sample(long timeMs, long nanos) throws IOException {
        HostInfo host = proc.host();
        Map<Long, Long> ticks = new HashMap<>();
        TreeMap<String, Container> containers = new TreeMap<>();
        for (long pid : proc.pids()) {
            Optional<ProcessInfo> read = proc.process(pid);
            if (read.isEmpty()) {
                continue;
            }
            ProcessInfo p = read.get();
            ticks.put(pid, p.cpuTicks());
            String name = containerNames.apply(p.containerId());
            Container c = containers.computeIfAbsent(name + "\0" + p.containerId(), k -> new Container(p.containerId()));
            if (c.firstPid < 0) {
                c.firstPid = pid;
            }
            Group g = c.processes.computeIfAbsent(p.name(), k -> new Group());
            g.pids++;
            g.rssKb += p.rssKb();
            Long before = lastTicks.get(pid);
            if (before != null && p.cpuTicks() >= before) {
                g.ticks += p.cpuTicks() - before;
                g.cpuKnown = true;
            }
        }
        Map<String, NetBytes> net = new HashMap<>();
        for (Container c : containers.values()) {
            proc.containerNet(c.firstPid).ifPresent(bytes -> net.put(c.id, bytes));
        }

        List<ResourceRow> rows = new ArrayList<>();
        if (startNanos >= 0) {
            double interval = (nanos - lastNanos) / 1e9;
            double elapsed = (nanos - startNanos) / 1e9;
            for (Map.Entry<String, Container> entry : containers.entrySet()) {
                String name = entry.getKey().substring(0, entry.getKey().indexOf('\0'));
                Container c = entry.getValue();
                int pids = 0;
                long ticksSum = 0;
                boolean cpuKnown = false;
                long rssSum = 0;
                for (Map.Entry<String, Group> process : c.processes.entrySet()) {
                    Group g = process.getValue();
                    rows.add(new ResourceRow(timeMs, elapsed, interval, node, "process", name, process.getKey(),
                            g.pids, g.cpuKnown ? cpuPercent(g.ticks, interval) : Double.NaN, g.rssKb / KIB,
                            Double.NaN, Double.NaN));
                    pids += g.pids;
                    ticksSum += g.ticks;
                    cpuKnown |= g.cpuKnown;
                    rssSum += g.rssKb;
                }
                NetBytes now = net.get(c.id);
                NetBytes before = lastNet.get(c.id);
                double[] kb = delta(before, now);
                rows.add(new ResourceRow(timeMs, elapsed, interval, node, "container", name, "", pids,
                        cpuKnown ? cpuPercent(ticksSum, interval) : Double.NaN, rssSum / KIB, kb[0], kb[1]));
            }
            long total = host.cpu().total() - lastCpu.total();
            long busy = host.cpu().busy() - lastCpu.busy();
            double nodeCpu = total > 0 ? 100.0 * host.cores() * busy / total : Double.NaN;
            double[] kb = delta(lastHostNet, host.net());
            rows.add(new ResourceRow(timeMs, elapsed, interval, node, "node", "", "", 0, nodeCpu,
                    (host.memTotalKb() - host.memAvailableKb()) / KIB, kb[0], kb[1]));
        } else {
            startNanos = nanos;
        }
        lastNanos = nanos;
        lastCpu = host.cpu();
        lastHostNet = host.net();
        lastTicks = ticks;
        lastNet = net;
        return rows;
    }

    private static double cpuPercent(long ticks, double intervalS) {
        return 100.0 * ticks / ProcFs.TICKS_PER_SECOND / intervalS;
    }

    /** KiB received and sent between two readings; unknown if either is missing or a counter restarted. */
    private static double[] delta(NetBytes before, NetBytes now) {
        if (before == null || now == null || now.rx() < before.rx() || now.tx() < before.tx()) {
            return new double[] {Double.NaN, Double.NaN};
        }
        return new double[] {(now.rx() - before.rx()) / KIB, (now.tx() - before.tx()) / KIB};
    }
}
