package com.thescratchers.searchengine.monitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/** A directory with the layout of {@code /proc}, for the tests. */
final class FakeProc {

    static final String CONTAINER_A = "a".repeat(64);
    static final String CONTAINER_B = "b".repeat(64);

    final Path root;

    FakeProc(Path root) {
        this.root = root;
    }

    /** Totals of the node: aggregate CPU ticks (busy, idle), 4 cores, memory and eth0 bytes. */
    FakeProc host(long busyTicks, long idleTicks, long memTotalKb, long memAvailableKb, long ethRx, long ethTx)
            throws IOException {
        write("stat", "cpu  " + busyTicks + " 0 0 " + idleTicks + " 0 0 0 0 0 0\n"
                + "cpu0 1 0 0 1 0 0 0 0 0 0\ncpu1 1 0 0 1 0 0 0 0 0 0\n"
                + "cpu2 1 0 0 1 0 0 0 0 0 0\ncpu3 1 0 0 1 0 0 0 0 0 0\nintr 0\n");
        write("meminfo", "MemTotal:       " + memTotalKb + " kB\nMemFree:          1000 kB\n"
                + "MemAvailable:   " + memAvailableKb + " kB\n");
        write("1/net/dev", netDev("eth0", ethRx, ethTx) + "docker0: 999999 0 0 0 0 0 0 0 999999 0 0 0 0 0 0 0\n"
                + "vethab12: 777 0 0 0 0 0 0 0 777 0 0 0 0 0 0 0\n");
        write("1/cgroup", "0::/init.scope\n");
        write("version", "Linux version 6.6.0-test (gcc) #1 SMP\n");
        return this;
    }

    /** A process of {@code container} with {@code ticks} of user+system time and {@code rssKb}. */
    FakeProc process(long pid, String container, String cmdline, long ticks, long rssKb) throws IOException {
        String dir = Long.toString(pid) + "/";
        write(dir + "cgroup", "0::/../../system.slice/docker-" + container + ".scope\n");
        long user = ticks / 2;
        write(dir + "stat", pid + " (java (x) y) S 1 1 1 0 -1 4194560 100 0 0 0 " + user + " " + (ticks - user)
                + " 0 0 20 0 30 0 1000 0 0\n");
        write(dir + "status", "Name:\tjava\nVmPeak:\t  999 kB\nVmRSS:\t   " + rssKb + " kB\nThreads:\t30\n");
        write(dir + "cmdline", cmdline.replace(' ', '\0') + "\0");
        write(dir + "comm", "java\n");
        return this;
    }

    /** Network counters of the namespace of {@code pid} (its container). */
    FakeProc net(long pid, long rx, long tx) throws IOException {
        write(pid + "/net/dev", netDev("eth0", rx, tx));
        return this;
    }

    /** A kernel thread: no container in its cgroup. */
    FakeProc kernelThread(long pid) throws IOException {
        write(pid + "/cgroup", "0::/\n");
        write(pid + "/stat", pid + " (kthreadd) S 0 0 0 0 -1 0 0 0 0 0 5 5 0 0 20 0 1 0 0 0 0\n");
        return this;
    }

    void remove(long pid) throws IOException {
        try (Stream<Path> files = Files.walk(root.resolve(Long.toString(pid)))) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    private static String netDev(String iface, long rx, long tx) {
        return "Inter-|   Receive                            |  Transmit\n"
                + " face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets\n"
                + "    lo: 5000 10 0 0 0 0 0 0 5000 10 0 0 0 0 0 0\n"
                + "  " + iface + ": " + rx + " 10 0 0 0 0 0 0 " + tx + " 10 0 0 0 0 0 0\n";
    }

    private void write(String file, String content) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
