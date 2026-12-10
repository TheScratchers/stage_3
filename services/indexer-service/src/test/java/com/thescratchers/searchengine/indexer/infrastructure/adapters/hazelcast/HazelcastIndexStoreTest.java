package com.thescratchers.searchengine.indexer.infrastructure.adapters.hazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.infrastructure.HazelcastIndex;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.model.BookRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Design B index (documents/cluster.md, section 9.2) on two members on localhost, read through a
 * client as a search instance does.
 */
class HazelcastIndexStoreTest {

    private static HazelcastInstance member1;
    private static HazelcastInstance member2;
    private static HazelcastInstance client;
    private static HazelcastIndexStore store;

    @BeforeAll
    static void startCluster() throws IOException {
        int port1 = freePort();
        int port2 = freePort();
        List<String> members = List.of("127.0.0.1:" + port1, "127.0.0.1:" + port2);
        String cluster = "test-" + UUID.randomUUID();
        member1 = Hazelcast.newHazelcastInstance(settings(members, port1, cluster).memberConfig()
                .setProperty("hazelcast.wait.seconds.before.join", "0"));
        member2 = Hazelcast.newHazelcastInstance(settings(members, port2, cluster).memberConfig()
                .setProperty("hazelcast.wait.seconds.before.join", "0"));
        client = HazelcastClient.newHazelcastClient(settings(members, port1, cluster).clientConfig());
        store = new HazelcastIndexStore(member1);
    }

    @AfterAll
    static void stopCluster() {
        client.shutdown();
        Hazelcast.shutdownAll();
    }

    @BeforeEach
    void clearIndex() {
        HazelcastIndex.MAPS.forEach(map -> member1.getMap(map).clear());
    }

    @Test
    void reindexingABookShowsOnlyItsNewVersion() throws Exception {
        store.indexBook(book(1), Map.of("whale", 1, "sea", 2));
        store.indexBook(book(2), Map.of("sea", 7));
        store.indexBook(book(1), Map.of("sea", 3, "ship", 1));

        HazelcastIndex.Read read = HazelcastIndex.read(client, List.of("whale", "sea", "ship"));
        assertEquals(Map.of("sea", Map.of(1, 3, 2, 7), "ship", Map.of(1, 1)), read.frequencies());
        assertEquals(book(1), read.books().get(1).record());
        assertNull(HazelcastIndex.postings(client).get("whale"), "a term left without postings is removed");
        assertEquals(Set.of("sea", "ship"), Set.of(HazelcastIndex.bookTerms(client).get(1)));
        assertEquals(List.of(1, 2), store.bookIds());
        assertEquals(2, store.countBooks());
        assertTrue(store.lastUpdate().isPresent());
        assertTrue(store.sizeBytes() > 0);
    }

    @Test
    void writersOnDifferentMembersDoNotLosePostingsOfASharedTerm() throws Exception {
        List<HazelcastIndexStore> stores = List.of(store, new HazelcastIndexStore(member2));
        ExecutorService writers = Executors.newFixedThreadPool(4);
        List<Future<?>> done = new ArrayList<>();
        for (int bookId = 1; bookId <= 80; bookId++) {
            int id = bookId;
            done.add(writers.submit(() -> stores.get(id % 2).indexBook(book(id), Map.of("the", id))));
        }
        for (Future<?> write : done) {
            write.get();
        }
        writers.shutdown();

        assertEquals(80, HazelcastIndex.read(client, List.of("the")).frequencies().get("the").size());
        assertEquals(80, HazelcastIndex.postings(client).get("the").size(), "one generation per book");
    }

    @Test
    void anUpdateThatDiedBeforeItsCommitIsInvisibleAndTheNextUpdateRemovesIt() throws Exception {
        store.indexBook(book(5), Map.of("sea", 1));
        // An indexer died after step 1 of an update with generation 999: book_terms and postings only.
        HazelcastIndex.bookTerms(member1).set(5, new String[] {"sea", "ghost"});
        HazelcastIndex.postings(member1).executeOnKeys(Set.of("sea", "ghost"),
                new HazelcastIndexStore.AddPostings(5, 999, Map.of("sea", 9, "ghost", 1)));

        assertEquals(Map.of("sea", Map.of(5, 1)), HazelcastIndex.read(client, List.of("sea", "ghost")).frequencies());

        store.indexBook(book(5), Map.of("sea", 2));
        assertEquals(Map.of("sea", Map.of(5, 2)), HazelcastIndex.read(client, List.of("sea", "ghost")).frequencies());
        assertNull(HazelcastIndex.postings(client).get("ghost"));
        assertEquals(1, HazelcastIndex.postings(client).get("sea").size());
    }

    @Test
    void aBookIsRemovedOnlyIfIndexedBeforeTheCutoff() throws Exception {
        Instant before = Instant.now().minusSeconds(60);
        store.indexBook(book(7), Map.of("river", 4));

        assertFalse(store.deleteBookIndexedBefore(7, before));
        assertTrue(store.deleteBookIndexedBefore(7, Instant.now().plusSeconds(60)));
        assertFalse(store.deleteBookIndexedBefore(7, Instant.now().plusSeconds(60)), "already removed");

        assertEquals(0, store.countBooks());
        assertTrue(store.lastUpdate().isEmpty());
        assertNull(HazelcastIndex.postings(client).get("river"));
        assertNull(HazelcastIndex.bookTerms(client).get(7));
    }

    private static BookRecord book(int id) {
        return new BookRecord(id, "Book " + id, id % 2 == 0 ? null : "Author", "en", id % 3 == 0 ? null : 1900 + id);
    }

    private static HazelcastSettings settings(List<String> members, int port, String cluster) {
        return new HazelcastSettings(members, port, 1, cluster, "127.0.0.1", false);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
