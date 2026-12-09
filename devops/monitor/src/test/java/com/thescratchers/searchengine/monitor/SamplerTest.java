package com.thescratchers.searchengine.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SamplerTest {

    private static final long SECOND = 1_000_000_000L;
    private static final String SEARCH = "java -Xmx1g -jar /app/search-engine-service.jar";
    private static final String INDEXER = "java -Xmx1g -jar /app/indexer-service.jar";

    @TempDir
    Path dir;

    private FakeProc proc;
    private Sampler sampler;

    @BeforeEach
    void setUp() {
        proc = new FakeProc(dir);
        Function<String, String> names = Map.of(
                FakeProc.CONTAINER_A, "ts-a-n1-w1-worker-1",
                FakeProc.CONTAINER_B, "ts-a-n1-w1-gateway-1")::get;
        sampler = new Sampler(new ProcFs(dir), names, "n1");
    }

    private static ResourceRow row(List<ResourceRow> rows, String scope, String container, String process) {
        return rows.stream()
                .filter(r -> r.scope().equals(scope) && r.container().equals(container) && r.process().equals(process))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row " + scope + "/" + container + "/" + process + " in " + rows));
    }

    @Test
    void theFirstReadingOnlySetsTheStartingPoint() throws Exception {
        proc.host(0, 0, 1024, 1024, 0, 0).process(10, FakeProc.CONTAINER_A, SEARCH, 0, 1024).net(10, 0, 0);
        assertEquals(List.of(), sampler.sample(1_000, 0));
    }

    @Test
    void measuresEachProcessEachContainerAndTheNodeOverTheInterval() throws Exception {
        proc.host(1_000, 1_000, 16 * 1024 * 1024, 12 * 1024 * 1024, 10_000, 5_000)
                .process(10, FakeProc.CONTAINER_A, SEARCH, 100, 300 * 1024).net(10, 1_000, 2_000)
                .process(11, FakeProc.CONTAINER_A, INDEXER, 500, 200 * 1024).net(11, 1_000, 2_000)
                .process(20, FakeProc.CONTAINER_B, "nginx: master process nginx", 10, 4 * 1024).net(20, 0, 0)
                .process(21, FakeProc.CONTAINER_B, "nginx: worker process", 10, 6 * 1024).net(21, 0, 0);
        sampler.sample(1_000, 0);

        // Two seconds later: search used 1.5 s of CPU, the indexer 0.2 s, nginx 0.1 s in total.
        proc.host(1_000 + 300, 1_000 + 500, 16 * 1024 * 1024, 11 * 1024 * 1024, 10_000 + 4 * 1024, 5_000 + 2048)
                .process(10, FakeProc.CONTAINER_A, SEARCH, 100 + 150, 310 * 1024).net(10, 1_000 + 10 * 1024, 2_000 + 20 * 1024)
                .process(11, FakeProc.CONTAINER_A, INDEXER, 500 + 20, 200 * 1024).net(11, 1_000 + 10 * 1024, 2_000 + 20 * 1024)
                .process(20, FakeProc.CONTAINER_B, "nginx: master process nginx", 10, 4 * 1024).net(20, 512, 1024)
                .process(21, FakeProc.CONTAINER_B, "nginx: worker process", 10 + 10, 6 * 1024).net(21, 512, 1024);
        List<ResourceRow> rows = sampler.sample(3_000, 2 * SECOND);

        ResourceRow search = row(rows, "process", "ts-a-n1-w1-worker-1", "search");
        assertEquals(75.0, search.cpuPercent(), 1e-9);
        assertEquals(310.0, search.memMb(), 1e-9);
        assertEquals(1, search.pids());
        assertTrue(Double.isNaN(search.netRxKb()), "network is counted per container, not per process");
        assertEquals(2.0, search.intervalS(), 1e-9);
        assertEquals(3_000, search.timeMs());

        assertEquals(10.0, row(rows, "process", "ts-a-n1-w1-worker-1", "indexer").cpuPercent(), 1e-9);

        ResourceRow worker = row(rows, "container", "ts-a-n1-w1-worker-1", "");
        assertEquals(85.0, worker.cpuPercent(), 1e-9);
        assertEquals(510.0, worker.memMb(), 1e-9);
        assertEquals(2, worker.pids());
        assertEquals(10.0, worker.netRxKb(), 1e-9);
        assertEquals(20.0, worker.netTxKb(), 1e-9);

        ResourceRow nginx = row(rows, "process", "ts-a-n1-w1-gateway-1", "nginx");
        assertEquals(2, nginx.pids());
        assertEquals(5.0, nginx.cpuPercent(), 1e-9);
        assertEquals(10.0, nginx.memMb(), 1e-9);
        assertEquals(0.5, row(rows, "container", "ts-a-n1-w1-gateway-1", "").netRxKb(), 1e-9);

        ResourceRow node = row(rows, "node", "", "");
        // 300 busy of 800 ticks on 4 cores = 150 % (1.5 cores busy).
        assertEquals(150.0, node.cpuPercent(), 1e-9);
        assertEquals(5 * 1024.0, node.memMb(), 1e-9);
        assertEquals(4.0, node.netRxKb(), 1e-9);
        assertEquals(2.0, node.netTxKb(), 1e-9);

        assertEquals(List.of("gateway-1/nginx", "gateway-1/", "worker-1/indexer", "worker-1/search", "worker-1/", "/"),
                rows.stream().map(r -> r.container().replace("ts-a-n1-w1-", "") + "/" + r.process()).toList(),
                "containers in name order, each after its processes, the node last");
    }

    @Test
    void aProcessOrContainerThatAppearsCountsItsMemoryButNotYetItsCpuOrNetwork() throws Exception {
        proc.host(0, 100, 1024, 1024, 0, 0).process(10, FakeProc.CONTAINER_A, SEARCH, 100, 1024).net(10, 0, 0);
        sampler.sample(1_000, 0);
        proc.remove(10);
        proc.host(50, 150, 1024, 1024, 0, 0)
                .process(12, FakeProc.CONTAINER_B, SEARCH, 300, 2048).net(12, 4096, 4096);
        List<ResourceRow> rows = sampler.sample(2_000, SECOND);

        ResourceRow restarted = row(rows, "process", "ts-a-n1-w1-gateway-1", "search");
        assertTrue(Double.isNaN(restarted.cpuPercent()));
        assertEquals(2.0, restarted.memMb(), 1e-9);
        assertTrue(Double.isNaN(row(rows, "container", "ts-a-n1-w1-gateway-1", "").netRxKb()));
        assertEquals(3, rows.size(), "the container that disappeared has no row");

        proc.host(100, 200, 1024, 1024, 0, 0)
                .process(12, FakeProc.CONTAINER_B, SEARCH, 350, 2048).net(12, 8192, 4096);
        rows = sampler.sample(3_000, 2 * SECOND);
        assertEquals(50.0, row(rows, "process", "ts-a-n1-w1-gateway-1", "search").cpuPercent(), 1e-9);
        assertEquals(4.0, row(rows, "container", "ts-a-n1-w1-gateway-1", "").netRxKb(), 1e-9);
    }
}
