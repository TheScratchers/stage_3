package com.thescratchers.searchengine.search.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState;
import com.thescratchers.searchengine.search.architecture.ports.IndexCopy;
import com.thescratchers.searchengine.search.architecture.ports.PeerFeeds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps the Design A index copy of a search instance up to date by pulling the change feeds of its
 * {@code INDEX_PEERS} (documents/cluster.md, section 9.1, "Pull").
 *
 * <p>A pull round asks every peer for its versions and, for every origin the copy is behind on,
 * asks for pages of changes until it holds the version the peer reported. Rounds run every second
 * and whenever a {@code BookIndexed} event arrives ({@link #requestPull()}), always on the same
 * single thread, so the copy has one writer. A peer that is down is skipped until the next round.
 * The filter values cache is invalidated after every page that changed the copy, because the
 * {@code BookIndexed} event that invalidated it may arrive before the change is pulled.
 *
 * <p>After every round it publishes a {@link ReplicationState} ({@link #state()}), which the
 * readiness check of the search instance uses (section 9.1, "Readiness").
 */
public final class IndexReplicator implements AutoCloseable {

    /** Time between two pull rounds. */
    public static final Duration PULL_INTERVAL = Duration.ofSeconds(1);

    /** Changes asked for per page: a page carries the complete postings of every book in it. */
    public static final int PAGE_LIMIT = 10;

    /** Default of {@code INDEX_MAX_LAG_SECONDS}. */
    public static final Duration DEFAULT_MAX_LAG = Duration.ofSeconds(10);

    private static final Logger LOG = LoggerFactory.getLogger(IndexReplicator.class);

    private final IndexCopy copy;
    private final PeerFeeds feeds;
    private final List<String> peers;
    private final FilterValuesCache cache;
    private final Duration interval;
    private final ScheduledExecutorService executor;
    private final ReplicationTracker tracker;
    private final AtomicBoolean pullRequested = new AtomicBoolean();
    /** Peers that failed in the last round, to log a change of state once. Used by the pull thread only. */
    private final Set<String> unreachable = new HashSet<>();

    /**
     * @param peers  {@code host:port} of the peers to pull from, without this instance
     *               (see {@link #peersExcept})
     * @param maxLag {@code INDEX_MAX_LAG_SECONDS}, for the {@link ReplicationState}
     */
    public IndexReplicator(IndexCopy copy, PeerFeeds feeds, List<String> peers, FilterValuesCache cache,
                           Duration maxLag) {
        this(copy, feeds, peers, cache, maxLag, PULL_INTERVAL, Clock.systemUTC());
    }

    IndexReplicator(IndexCopy copy, PeerFeeds feeds, List<String> peers, FilterValuesCache cache,
                    Duration maxLag, Duration interval, Clock clock) {
        this.tracker = new ReplicationTracker(clock, maxLag);
        this.copy = copy;
        this.feeds = feeds;
        this.peers = List.copyOf(peers);
        this.cache = cache;
        this.interval = interval;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "index-replicator");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Parses {@code INDEX_PEERS}, a comma-separated {@code host:port} list that is the same on every
     * node, and drops {@code self} ({@code ADVERTISE_HOST:SEARCH_PORT}) and duplicates.
     */
    public static List<String> peersExcept(String indexPeers, String self) {
        if (indexPeers == null) {
            return List.of();
        }
        return Arrays.stream(indexPeers.split(","))
                .map(String::trim)
                .filter(peer -> !peer.isEmpty() && !peer.equalsIgnoreCase(self))
                .distinct()
                .toList();
    }

    /** The state of the pull after the last completed round; safe to call from any thread. */
    public ReplicationState state() {
        return tracker.state();
    }

    /** Starts the pull rounds: the first one now, then one every {@link #PULL_INTERVAL}. */
    public void start() {
        LOG.info("Pulling index changes from {} every {} ms", peers, interval.toMillis());
        executor.scheduleWithFixedDelay(this::pullSafely, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Asks for a pull round as soon as possible, on the pull thread. Requests that arrive while one
     * is still waiting are merged into it; a request during a round queues the next one, so a change
     * announced meanwhile is not missed.
     */
    public void requestPull() {
        if (!pullRequested.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                pullRequested.set(false);
                pullSafely();
            });
        } catch (RejectedExecutionException e) {
            pullRequested.set(false); // closed
        }
    }

    /**
     * Runs one pull round on the calling thread. Only for tests and for callers that do not use
     * {@link #start()}: two rounds must not run at the same time.
     *
     * @throws StorageException if the copy cannot be read or written; the round stops there
     */
    public PullRound pullOnce() throws StorageException {
        Map<String, Long> held = new HashMap<>(copy.versions());
        Map<String, Long> highestSeen = new TreeMap<>();
        List<String> reached = new ArrayList<>();
        int stored = 0;
        for (String peer : peers) {
            Map<String, Long> versions;
            try {
                versions = feeds.versions(peer);
            } catch (IOException e) {
                markUnreachable(peer, e);
                continue;
            }
            markReachable(peer);
            reached.add(peer);
            for (Map.Entry<String, Long> entry : versions.entrySet()) {
                highestSeen.merge(entry.getKey(), entry.getValue(), Math::max);
            }
            try {
                for (Map.Entry<String, Long> entry : versions.entrySet()) {
                    stored += catchUp(peer, entry.getKey(), entry.getValue(), held);
                }
            } catch (IOException | IllegalArgumentException e) {
                // IllegalArgumentException: the copy rejected a malformed page; skip this peer only.
                markUnreachable(peer, e);
            }
        }
        tracker.record(reached, highestSeen, held);
        return new PullRound(reached, highestSeen, stored);
    }

    /** Applies pages of {@code origin} from {@code peer} until the copy holds {@code target}. */
    private int catchUp(String peer, String origin, long target, Map<String, Long> held)
            throws IOException, StorageException {
        int stored = 0;
        long after = held.getOrDefault(origin, 0L);
        while (after < target) {
            Optional<ChangePage> page = feeds.changes(peer, origin, after, PAGE_LIMIT);
            if (page.isEmpty()) {
                LOG.debug("{} no longer holds origin {}", peer, origin);
                break;
            }
            if (!page.get().origin().equals(origin) || page.get().upTo() <= after) {
                throw new IOException(peer + " answered a page of " + page.get().origin() + " up to "
                        + page.get().upTo() + " when asked for " + origin + " after " + after);
            }
            int applied = copy.apply(page.get());
            if (applied > 0) {
                cache.invalidate();
                stored += applied;
            }
            after = page.get().upTo();
            held.put(origin, after);
        }
        return stored;
    }

    private void pullSafely() {
        try {
            PullRound round = pullOnce();
            if (round.stored() > 0) {
                LOG.debug("Applied {} index changes from {}", round.stored(), round.reached());
            }
        } catch (StorageException | RuntimeException e) {
            // A scheduled task that throws is never run again: log and wait for the next round.
            LOG.warn("Index pull round failed", e);
        }
    }

    private void markUnreachable(String peer, Exception e) {
        if (unreachable.add(peer)) {
            LOG.warn("Cannot pull index changes from {}: {}", peer, e.toString());
        }
    }

    private void markReachable(String peer) {
        if (unreachable.remove(peer)) {
            LOG.info("Pulling index changes from {} again", peer);
        }
    }

    /** Stops the pull rounds, waiting for a round in progress to finish. */
    @Override
    public void close() {
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                LOG.warn("The index pull round did not stop within 5 s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Outcome of one pull round.
     *
     * @param reached     peers that answered {@code GET /index/versions}
     * @param highestSeen for every origin, the highest version reported by a peer that answered
     * @param stored      changes stored in the copy (0 if the searchable index did not change)
     */
    public record PullRound(List<String> reached, Map<String, Long> highestSeen, int stored) {

        public PullRound {
            reached = List.copyOf(reached);
            highestSeen = Map.copyOf(highestSeen);
        }
    }
}
