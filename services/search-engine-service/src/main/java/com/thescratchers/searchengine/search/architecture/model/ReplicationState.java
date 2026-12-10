package com.thescratchers.searchengine.search.architecture.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Snapshot of the pull of a Design A index copy, for the readiness of the search instance
 * (documents/cluster.md, section 9.1, "Readiness"). It is immutable: the replicator publishes a
 * new one after every pull round. Lags are computed when asked, so they keep growing while no
 * round completes.
 *
 * @param startedAt   when the replicator started; the starting catch-up is measured from here
 * @param caughtUp    whether the starting catch-up has finished: the copy reached the highest
 *                    version reported for every origin by the peers that answered or, if no peer
 *                    answered, it already had data and {@code maxLag} has passed. Once true, it stays
 *                    true
 * @param origins     the state of every origin the copy holds or has seen on a reachable peer,
 *                    ordered by origin
 * @param lastRoundAt when the last pull round completed, or {@code null} if none has
 * @param maxLag      {@code INDEX_MAX_LAG_SECONDS}
 */
public record ReplicationState(Instant startedAt, boolean caughtUp, Map<String, OriginState> origins,
                               Instant lastRoundAt, Duration maxLag) {

    public ReplicationState {
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(maxLag, "maxLag");
        origins = Collections.unmodifiableMap(new TreeMap<>(origins));
    }

    /** The longest time any origin has been waiting for a version, or zero if none is waiting. */
    public Duration lag(Instant now) {
        Duration longest = Duration.ZERO;
        for (OriginState origin : origins.values()) {
            Duration lag = origin.lag(now);
            if (lag.compareTo(longest) > 0) {
                longest = lag;
            }
        }
        return longest;
    }

    /**
     * The rule of section 9.1: the starting catch-up has finished and no version seen on a reachable
     * peer has been waiting for longer than {@code maxLag}. It is what {@code GET /ready} of a
     * Design A search instance reports on top of its local index being readable.
     */
    public boolean ready(Instant now) {
        return notReadyReason(now).isEmpty();
    }

    /**
     * Why the copy is not ready, in the words of {@code GET /ready}, or empty when it is.
     *
     * <p>While starting it names the origin that is furthest behind ({@code index version 41 < 42 of
     * origin n1-w1:3f2a, still catching up}), or says that no peer has answered yet. Once running it
     * names the origin whose missing version has waited longer than {@code maxLag}.
     */
    public Optional<String> notReadyReason(Instant now) {
        if (!caughtUp) {
            return Optional.of(behind(now).map(o -> "index " + o + ", still catching up")
                    .orElse(lastRoundAt == null ? "index copy has not completed a pull round yet"
                            : isEmpty() ? "index copy is empty and no peer has answered"
                            : "no peer has answered yet"));
        }
        if (lag(now).compareTo(maxLag) > 0) {
            return Optional.of(behind(now).map(o -> "index " + o + ", waiting for more than " + maxLag.toSeconds() + " s")
                    .orElse("index copy lags by more than " + maxLag.toSeconds() + " s"));
        }
        return Optional.empty();
    }

    /** Whether the copy has applied no version of any origin yet. */
    private boolean isEmpty() {
        return origins.values().stream().noneMatch(origin -> origin.applied() > 0);
    }

    /** {@code version a < b of origin o} for the origin that has waited longest, if any is behind. */
    private Optional<String> behind(Instant now) {
        String worst = null;
        Duration longest = Duration.ofSeconds(-1);
        for (Map.Entry<String, OriginState> entry : origins.entrySet()) {
            OriginState origin = entry.getValue();
            if (origin.highestSeen() > origin.applied() && origin.lag(now).compareTo(longest) > 0) {
                worst = entry.getKey();
                longest = origin.lag(now);
            }
        }
        if (worst == null) {
            return Optional.empty();
        }
        OriginState origin = origins.get(worst);
        return Optional.of("version " + origin.applied() + " < " + origin.highestSeen() + " of origin " + worst);
    }

    /**
     * The pull state of one origin.
     *
     * @param applied      version the copy holds (0 if none)
     * @param highestSeen  highest version reported by a peer that answered the last round (0 if no
     *                     such peer holds the origin)
     * @param waitingSince when the oldest version the copy still misses was first seen, or
     *                     {@code null} if it misses none
     */
    public record OriginState(long applied, long highestSeen, Instant waitingSince) {

        /** How long the oldest missing version has been waiting, or zero. */
        public Duration lag(Instant now) {
            if (waitingSince == null || !now.isAfter(waitingSince)) {
                return Duration.ZERO;
            }
            return Duration.between(waitingSince, now);
        }
    }
}
