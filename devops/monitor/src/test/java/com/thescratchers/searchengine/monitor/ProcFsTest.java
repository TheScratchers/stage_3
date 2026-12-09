package com.thescratchers.searchengine.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thescratchers.searchengine.monitor.ProcFs.HostInfo;
import com.thescratchers.searchengine.monitor.ProcFs.NetBytes;
import com.thescratchers.searchengine.monitor.ProcFs.ProcessInfo;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcFsTest {

    @TempDir
    Path dir;

    @Test
    void cpuTicksAreCountedAfterTheCommandNameEvenWithSpacesAndParentheses() {
        String stat = "42 (java (x) y) S 1 1 1 0 -1 4194560 100 0 0 0 250 50 0 0 20 0 30 0 1000 0 0";
        assertEquals(300, ProcFs.cpuTicks(stat));
    }

    @Test
    void containerIdIsFoundUnderBothCgroupDrivers() {
        String id = "0123456789abcdef".repeat(4);
        assertEquals(Optional.of(id), ProcFs.containerId("0::/docker/" + id + "\n"));
        assertEquals(Optional.of(id), ProcFs.containerId("0::/../system.slice/docker-" + id + ".scope\n"));
        assertEquals(Optional.of(id), ProcFs.containerId("12:memory:/docker/" + id + "\n1:name=systemd:/\n"));
        assertEquals(Optional.empty(), ProcFs.containerId("0::/init.scope\n"));
    }

    @Test
    void rssIsZeroForAProcessWithoutResidentMemory() {
        assertEquals(1234, ProcFs.rssKb("Name:\tjava\nVmRSS:\t    1234 kB\n"));
        assertEquals(0, ProcFs.rssKb("Name:\tzombie\nState:\tZ\n"));
    }

    @Test
    void nodeNetworkLeavesOutLoopbackAndDockerBridges() {
        assertTrue(ProcFs.isExternalInterface("eth0"));
        assertTrue(ProcFs.isExternalInterface("enp3s0"));
        assertFalse(ProcFs.isExternalInterface("lo"));
        assertFalse(ProcFs.isExternalInterface("docker0"));
        assertFalse(ProcFs.isExternalInterface("veth1a2b3c"));
        assertFalse(ProcFs.isExternalInterface("br-0123456789ab"));
    }

    @Test
    void readsTheHostTotals() throws Exception {
        new FakeProc(dir).host(300, 700, 16_000_000, 10_000_000, 2048, 1024);
        HostInfo host = new ProcFs(dir).host();
        assertEquals(1000, host.cpu().total());
        assertEquals(300, host.cpu().busy());
        assertEquals(4, host.cores());
        assertEquals(16_000_000, host.memTotalKb());
        assertEquals(10_000_000, host.memAvailableKb());
        assertEquals(new NetBytes(2048, 1024), host.net());
        assertEquals("Linux version 6.6.0-test (gcc) #1 SMP", new ProcFs(dir).kernel());
    }

    @Test
    void listsOnlyContainerProcesses() throws Exception {
        new FakeProc(dir).host(0, 0, 1, 1, 0, 0)
                .process(100, FakeProc.CONTAINER_A, "java -Xmx1g -jar /app/indexer-service.jar", 40, 2048)
                .net(100, 10, 20)
                .kernelThread(2);
        ProcFs proc = new ProcFs(dir);
        assertEquals(List.of(1L, 2L, 100L), proc.pids());
        assertEquals(Optional.of(new ProcessInfo(100, 40, 2048, "indexer", FakeProc.CONTAINER_A)), proc.process(100));
        assertEquals(Optional.empty(), proc.process(1));
        assertEquals(Optional.empty(), proc.process(2));
        assertEquals(Optional.empty(), proc.process(999));
        assertEquals(Optional.of(new NetBytes(10, 20)), proc.containerNet(100));
    }
}
