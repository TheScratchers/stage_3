package com.thescratchers.searchengine.search.architecture.operations;

import com.thescratchers.searchengine.search.architecture.model.ReplicationState;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState.OriginState;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Turns the outcome of every pull round into a {@link ReplicationState} (documents/cluster.md,
 * section 9.1, "Readiness").
 *
 * <p>For every origin it remembers when each version the copy still misses was first seen on a
 * reachable peer, so the lag is that of the oldest missing version: a copy that catches up part of
 * the way is not charged for the time before. Versions above what the reachable peers report now
 * are forgotten, because only an unreachable peer holds them and they are not required.
 */
final class ReplicationTracker {

    private final Clock clock;
    private final Duration maxLag;
    private final Instant startedAt;
    /** Per origin: missing version → when it was first seen. */
    private final Map<String, NavigableMap<Long, Instant>> waiting = new HashMap<>();
    private boolean caughtUp;
    private volatile ReplicationState state;

    ReplicationTracker(Clock clock, Duration maxLag) {
        this.clock = clock;
        this.maxLag = maxLag;
        this.startedAt = clock.instant();
        this.state = new ReplicationState(startedAt, false, Map.of(), null, maxLag);
    }

    /** The latest snapshot; safe to call from any thread. */
    ReplicationState state() {
        return state;
    }

    /**
     * Records a completed round.
     *
     * @param reached     peers that answered
     * @param highestSeen highest version per origin reported by those peers
     * @param applied     version the copy holds per origin after the round
     */
    synchronized ReplicationState record(List<String> reached, Map<String, Long> highestSeen,
                                         Map<String, Long> applied) {
        Instant now = clock.instant();
        waiting.keySet().retainAll(highestSeen.keySet());
        Map<String, OriginState> origins = new TreeMap<>();
        Set<String> all = new HashSet<>(applied.keySet());
        all.addAll(highestSeen.keySet());
        for (String origin : all) {
            long have = applied.getOrDefault(origin, 0L);
            long seen = highestSeen.getOrDefault(origin, 0L);
            Instant waitingSince = null;
            if (highestSeen.containsKey(origin)) {
                NavigableMap<Long, Instant> missing = waiting.computeIfAbsent(origin, o -> new TreeMap<>());
                missing.headMap(have, true).clear();
                missing.tailMap(seen, false).clear();
                if (seen > have) {
                    missing.putIfAbsent(seen, now);
                }
                if (missing.isEmpty()) {
                    waiting.remove(origin);
                } else {
                    waitingSince = missing.firstEntry().getValue();
                }
            }
            origins.put(origin, new OriginState(have, seen, waitingSince));
        }
        if (!caughtUp) {
            caughtUp = reached.isEmpty()
                    ? !applied.isEmpty() && !now.isBefore(startedAt.plus(maxLag))
                    : waiting.isEmpty();
        }
        state = new ReplicationState(startedAt, caughtUp, origins, now, maxLag);
        return state;
    }
}
