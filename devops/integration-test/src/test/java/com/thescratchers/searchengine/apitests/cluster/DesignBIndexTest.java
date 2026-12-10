package com.thescratchers.searchengine.apitests.cluster;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.infrastructure.HazelcastIndex;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.hazelcast.HazelcastIndexStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Design B in one JVM (documents/cluster.md, section 9.2): three indexers' Hazelcast members with one
 * synchronous backup, written through {@link HazelcastIndexStore} and read through a client as a
 * search instance does. Each member stands for one node.
 */
class DesignBIndexTest {

    private static final int BOOKS = 120;
    private static final List<String> TERMS = List.of("the", "whale", "sea", "river");

    @AfterEach
    void stop() {
        HazelcastClient.shutdownAll();
        Hazelcast.shutdownAll();
    }

    @Test
    void theIndexSurvivesTheLossOfOneMemberWithOneBackup() throws Exception {
        List<Integer> ports = List.of(freePort(), freePort(), freePort());
        List<String> addresses = ports.stream().map(p -> "127.0.0.1:" + p).toList();
        String cluster = "design-b-" + UUID.randomUUID();
        List<HazelcastInstance> members = new ArrayList<>();
        for (int port : ports) {
            members.add(Hazelcast.newHazelcastInstance(new HazelcastSettings(addresses, port, 1, cluster, "127.0.0.1",
                    false).memberConfig().setProperty("hazelcast.wait.seconds.before.join", "0")));
        }
        HazelcastInstance search = HazelcastClient.newHazelcastClient(
                new HazelcastSettings(addresses, 0, 1, cluster, null, false).clientConfig());

        // Every indexer writes a third of the books; "the" is in all of them.
        for (int id = 1; id <= BOOKS; id++) {
            new HazelcastIndexStore(members.get(id % 3)).indexBook(
                    new BookRecord(id, "Book " + id, null, "en", 1900), Map.of("the", id, TERMS.get(1 + id % 3), 1));
        }
        HazelcastIndex.Read before = HazelcastIndex.read(search, TERMS);
        assertEquals(BOOKS, before.frequencies().get("the").size());

        // A node is lost abruptly: its primaries are promoted from the backups on the other two.
        members.get(1).getLifecycleService().terminate();
        HazelcastInstance survivor = members.get(0);
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!(survivor.getCluster().getMembers().size() == 2 && survivor.getPartitionService().isClusterSafe())
                && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        assertTrue(survivor.getPartitionService().isClusterSafe(), "backups restored on the survivors");

        assertEquals(before.frequencies(), HazelcastIndex.read(search, TERMS).frequencies());
        assertEquals(BOOKS, new HazelcastIndexStore(survivor).countBooks());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
