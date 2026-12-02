package com.thescratchers.searchengine.benchmarks.load;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.Locale;

/**
 * Measures the resources the load client itself uses while it runs one concurrency level, so that
 * a throughput ceiling can be attributed either to the services or to the load generator.
 *
 * <p>{@code client_cpu_percent} is the CPU time of this JVM during the level divided by the
 * wall-clock time (100 = one fully busy core); {@code host_cpu_percent} is the mean CPU load of the
 * whole machine sampled every {@value #SAMPLE_MS} ms (100 = every core busy), and
 * {@code client_heap_max_mb} the largest heap in use seen in those samples. If the client is close
 * to saturating its host, adding Search replicas cannot raise the measured throughput.
 */
final class ClientResources implements AutoCloseable {

    /** Header of {@code client-resources.csv}. */
    static final String CSV_HEADER = "clients,client_cpu_percent,host_cpu_percent,host_cores,client_heap_max_mb";

    private static final long SAMPLE_MS = 500;
    private static final double BYTES_PER_MB = 1024.0 * 1024.0;

    private final com.sun.management.OperatingSystemMXBean os =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final int clients;
    private final long startWallNanos;
    private final long startCpuNanos;
    private final Thread sampler;
    private volatile boolean running = true;
    private double hostLoadSum;
    private int hostSamples;
    private double heapMaxMb;

    private ClientResources(int clients) {
        this.clients = clients;
        this.startWallNanos = System.nanoTime();
        this.startCpuNanos = os.getProcessCpuTime();
        this.sampler = new Thread(this::sample, "client-resources");
        this.sampler.setDaemon(true);
        this.sampler.start();
    }

    /** Starts measuring the level run with {@code clients} concurrent clients. */
    static ClientResources start(int clients) {
        return new ClientResources(clients);
    }

    private void sample() {
        while (running) {
            try {
                Thread.sleep(SAMPLE_MS);
            } catch (InterruptedException e) {
                return;
            }
            double load = os.getCpuLoad();
            double heapMb = memory.getHeapMemoryUsage().getUsed() / BYTES_PER_MB;
            synchronized (this) {
                if (load >= 0) {
                    hostLoadSum += load;
                    hostSamples++;
                }
                heapMaxMb = Math.max(heapMaxMb, heapMb);
            }
        }
    }

    /** Stops sampling and returns the CSV row of this level. */
    synchronized String csvRow() {
        close();
        double wallNanos = Math.max(1, System.nanoTime() - startWallNanos);
        double clientCpu = 100.0 * (os.getProcessCpuTime() - startCpuNanos) / wallNanos;
        double hostCpu = hostSamples == 0 ? Double.NaN : 100.0 * hostLoadSum / hostSamples;
        return String.format(Locale.ROOT, "%d,%.1f,%.1f,%d,%.1f", clients, clientCpu, hostCpu,
                os.getAvailableProcessors(), heapMaxMb);
    }

    @Override
    public void close() {
        running = false;
        sampler.interrupt();
    }
}
