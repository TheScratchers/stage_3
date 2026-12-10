package com.thescratchers.searchengine.search.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.FilterValues;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState.OriginState;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import com.thescratchers.searchengine.search.architecture.operations.IndexReplicator.PullRound;
import com.thescratchers.searchengine.search.architecture.ports.IndexCopy;
import com.thescratchers.searchengine.search.architecture.ports.IndexReader;
import com.thescratchers.searchengine.search.architecture.ports.PeerFeeds;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexReplicatorTest {

    private static final String A = "n1-w1:aaaa";
    private static final String B = "n2-w1:bbbb";
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final Duration MAX_LAG = Duration.ofSeconds(10);

    private final FakeCopy copy = new FakeCopy();
    private final FakePeers peers = new FakePeers();
    private final CountingReader reader = new CountingReader();
    private final FilterValuesCache cache = new FilterValuesCache(reader);
    private IndexReplicator replicator;

    @AfterEach
    void tearDown() {
        if (replicator != null) {
            replicator.close();
        }
    }

    @Test
    void peersExceptDropsItselfBlanksAndDuplicates() {
        assertEquals(List.of("n1:7002", "n2:7003"),
                IndexReplicator.peersExcept(" n1:7002, n1:7003 ,,n2:7003,n1:7002 ", "n1:7003"));
        assertEquals(List.of(), IndexReplicator.peersExcept(null, "n1:7003"));
        assertEquals(List.of(), IndexReplicator.peersExcept("", "n1:7003"));
    }

    @Test
    void pullsPagesUntilItHoldsTheVersionOfThePeer() throws Exception {
        peers.add("p1", A, 25);
        replicator = replicator(List.of("p1"));

        PullRound round = replicator.pullOnce();

        assertEquals(Map.of(A, 25L), copy.versions());
        assertEquals(List.of("p1 " + A + " after 0", "p1 " + A + " after 10", "p1 " + A + " after 20"),
                peers.changeCalls);
        assertEquals(new PullRound(List.of("p1"), Map.of(A, 25L), 25), round);
    }

    @Test
    void startsFromTheVersionTheCopyHoldsAndSkipsOriginsItHasCaughtUpOn() throws Exception {
        peers.add("p1", A, 25);
        peers.add("p1", B, 4);
        copy.versions.put(A, 20L);
        copy.versions.put(B, 4L);
        replicator = replicator(List.of("p1"));

        PullRound round = replicator.pullOnce();

        assertEquals(List.of("p1 " + A + " after 20"), peers.changeCalls);
        assertEquals(5, round.stored());
    }

    @Test
    void aSecondPeerIsNotAskedForWhatTheFirstOneGave() throws Exception {
        peers.add("p1", A, 5);
        peers.add("p2", A, 5);
        peers.add("p2", B, 3);
        replicator = replicator(List.of("p1", "p2"));

        PullRound round = replicator.pullOnce();

        assertEquals(List.of("p1 " + A + " after 0", "p2 " + B + " after 0"), peers.changeCalls);
        assertEquals(Map.of(A, 5L, B, 3L), round.highestSeen());
    }

    @Test
    void anUnreachablePeerIsSkippedAndItsVersionsAreNotSeen() throws Exception {
        peers.add("p1", A, 9);
        peers.add("p2", B, 3);
        peers.down.add("p1");
        replicator = replicator(List.of("p1", "p2"));

        PullRound round = replicator.pullOnce();

        assertEquals(List.of("p2"), round.reached());
        assertEquals(Map.of(B, 3L), round.highestSeen());
        assertEquals(Map.of(B, 3L), copy.versions());
    }

    @Test
    void aPageThatDoesNotAdvanceStopsThatPeerInsteadOfLooping() throws Exception {
        peers.add("p1", A, 5);
        peers.stuck.add("p1");
        peers.add("p2", B, 2);
        replicator = replicator(List.of("p1", "p2"));

        PullRound round = assertTimeoutPreemptively(Duration.ofSeconds(5), replicator::pullOnce);

        assertEquals(Map.of(B, 2L), copy.versions());
        assertEquals(2, round.stored());
    }

    @Test
    void aPeerServingAMalformedPageIsSkippedInsteadOfEndingTheRound() throws Exception {
        peers.add("p1", FakeCopy.MALFORMED, 1);
        peers.add("p2", B, 2);
        replicator = replicator(List.of("p1", "p2"));

        PullRound round = replicator.pullOnce();

        assertEquals(Map.of(B, 2L), copy.versions());
        assertEquals(2, round.stored());
    }

    @Test
    void theFilterValuesAreReloadedOnlyAfterTheCopyChanged() throws Exception {
        cache.enable();
        cache.get();
        peers.add("p1", A, 3);
        copy.versions.put(A, 3L);
        replicator = replicator(List.of("p1"));

        replicator.pullOnce();
        cache.get();
        assertEquals(1, reader.filterReads.get());

        peers.add("p1", A, 4);
        replicator.pullOnce();
        cache.get();
        assertEquals(2, reader.filterReads.get());
    }

    @Test
    void eachRoundPublishesTheReplicationState() throws Exception {
        peers.add("p1", A, 3);
        peers.add("p2", B, 2);
        peers.down.add("p2");
        replicator = replicator(List.of("p1", "p2"));
        assertFalse(replicator.state().caughtUp());

        replicator.pullOnce();

        ReplicationState state = replicator.state();
        assertTrue(state.caughtUp());
        assertEquals(Map.of(A, new OriginState(3, 3, null)), state.origins());
        assertTrue(state.ready(Instant.now()));
    }

    @Test
    void aRequestedPullRunsWithoutWaitingForTheInterval() throws Exception {
        peers.add("p1", A, 3);
        replicator = replicator(List.of("p1"));

        replicator.requestPull();

        awaitTrue(() -> copy.versions.getOrDefault(A, 0L) == 3L);
    }

    @Test
    void roundsKeepRunningAfterOneFails() throws Exception {
        peers.add("p1", A, 3);
        copy.failures.set(2);
        replicator = new IndexReplicator(copy, peers, List.of("p1"), cache, MAX_LAG, Duration.ofMillis(20),
                Clock.systemUTC());

        replicator.start();

        awaitTrue(() -> copy.versions.getOrDefault(A, 0L) == 3L);
        peers.add("p1", B, 1);
        awaitTrue(() -> copy.versions.getOrDefault(B, 0L) == 1L);
    }

    private IndexReplicator replicator(List<String> peerList) {
        return new IndexReplicator(copy, peers, peerList, cache, MAX_LAG, Duration.ofHours(1), Clock.systemUTC());
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "condition not met within " + WAIT);
            Thread.sleep(10);
        }
    }

    private static IndexChange upsert(long version) {
        return new IndexChange(version, ChangeType.UPSERT, "2026-12-10T10:00:00Z",
                new BookRecord((int) version, "Book " + version, null, null, null), Map.of("term", 1));
    }

    /**
     * Peers that serve pages like {@code SqliteIndexChanges}: one change per version, {@code up_to}
     * is the last version when the page is full and the origin's version otherwise.
     */
    private static final class FakePeers implements PeerFeeds {

        final Map<String, Map<String, Long>> held = new HashMap<>();
        final Set<String> down = new HashSet<>();
        /** Peers whose pages never advance. */
        final Set<String> stuck = new HashSet<>();
        final List<String> changeCalls = new ArrayList<>();

        synchronized void add(String peer, String origin, long version) {
            held.computeIfAbsent(peer, p -> new TreeMap<>()).put(origin, version);
        }

        @Override
        public synchronized Map<String, Long> versions(String peer) throws IOException {
            if (down.contains(peer)) {
                throw new IOException(peer + " is down");
            }
            return Map.copyOf(held.getOrDefault(peer, Map.of()));
        }

        @Override
        public synchronized Optional<ChangePage> changes(String peer, String origin, long after, int limit)
                throws IOException {
            changeCalls.add(peer + " " + origin + " after " + after);
            Long version = versions(peer).get(origin);
            if (version == null) {
                return Optional.empty();
            }
            if (stuck.contains(peer)) {
                return Optional.of(new ChangePage(origin, after, List.of()));
            }
            List<IndexChange> changes = new ArrayList<>();
            for (long v = after + 1; v <= version && changes.size() < limit; v++) {
                changes.add(upsert(v));
            }
            long upTo = changes.size() == limit ? changes.get(limit - 1).indexVersion() : version;
            return Optional.of(new ChangePage(origin, upTo, changes));
        }
    }

    /** A copy that only tracks versions; conflicts are tested on the real copy. */
    private static final class FakeCopy implements IndexCopy {

        /** Pages of this origin are rejected as malformed, as the real copy does. */
        static final String MALFORMED = "malformed:origin";

        final Map<String, Long> versions = new ConcurrentHashMap<>();
        final AtomicInteger failures = new AtomicInteger();

        @Override
        public Map<String, Long> versions() {
            return new TreeMap<>(versions);
        }

        @Override
        public synchronized int apply(ChangePage page) throws StorageException {
            if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new StorageException("disk full", null);
            }
            if (page.origin().equals(MALFORMED)) {
                throw new IllegalArgumentException("malformed page");
            }
            long held = versions.getOrDefault(page.origin(), 0L);
            int stored = (int) page.changes().stream().filter(c -> c.indexVersion() > held).count();
            versions.merge(page.origin(), page.upTo(), Math::max);
            return stored;
        }
    }

    /** Counts how often the filter values are read from the index. */
    private static final class CountingReader implements IndexReader {

        final AtomicInteger filterReads = new AtomicInteger();

        @Override
        public SearchPage search(SearchQuery query) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BookDetails> findBook(int bookId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FilterValues filterValues() {
            filterReads.incrementAndGet();
            return new FilterValues(0, List.of(), List.of(), null);
        }
    }
}
