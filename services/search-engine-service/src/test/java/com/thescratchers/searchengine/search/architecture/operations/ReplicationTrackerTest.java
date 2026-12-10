package com.thescratchers.searchengine.search.architecture.operations;

import com.thescratchers.searchengine.search.architecture.model.ReplicationState;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState.OriginState;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplicationTrackerTest {

    private static final String A = "n1-w1:aaaa";
    private static final String B = "n2-w1:bbbb";
    private static final Duration MAX_LAG = Duration.ofSeconds(10);
    private static final List<String> PEER = List.of("n1:7002");
    private static final List<String> NONE = List.of();

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    private final ReplicationTracker tracker = new ReplicationTracker(clock, MAX_LAG);

    @Test
    void aCopyThatHasNotPulledYetIsNotReady() {
        ReplicationState state = tracker.state();

        assertFalse(state.caughtUp());
        assertNull(state.lastRoundAt());
        assertFalse(state.ready(clock.instant()));
    }

    @Test
    void theStartingCatchUpEndsWhenTheCopyReachesWhatThePeersReported() {
        clock.advance(2);
        ReplicationState behind = tracker.record(PEER, Map.of(A, 5L, B, 3L), Map.of(A, 5L, B, 1L));
        assertFalse(behind.caughtUp());

        clock.advance(1);
        ReplicationState reached = tracker.record(PEER, Map.of(A, 5L, B, 3L), Map.of(A, 5L, B, 3L));

        assertTrue(reached.caughtUp());
        assertTrue(reached.ready(clock.instant()));
        assertEquals(Map.of(A, new OriginState(5, 5, null), B, new OriginState(3, 3, null)), reached.origins());
        assertEquals(clock.instant(), reached.lastRoundAt());
    }

    @Test
    void anEmptyClusterIsCaughtUpAtOnce() {
        assertTrue(tracker.record(PEER, Map.of(), Map.of()).caughtUp());
    }

    @Test
    void withoutPeersACopyWithDataIsCaughtUpAfterTheMaximumLag() {
        clock.advance(9);
        assertFalse(tracker.record(NONE, Map.of(), Map.of(A, 7L)).caughtUp());

        clock.advance(1);
        ReplicationState state = tracker.record(NONE, Map.of(), Map.of(A, 7L));

        assertTrue(state.caughtUp());
        assertEquals(Map.of(A, new OriginState(7, 0, null)), state.origins());
    }

    @Test
    void withoutPeersAnEmptyCopyNeverCatchesUp() {
        clock.advance(60);

        assertFalse(tracker.record(NONE, Map.of(), Map.of()).caughtUp());
    }

    @Test
    void aRunningCopyStaysReadyUntilAVersionWaitsLongerThanTheMaximumLag() {
        tracker.record(PEER, Map.of(A, 5L), Map.of(A, 5L));
        Instant seen = clock.advance(1);
        ReplicationState waiting = tracker.record(PEER, Map.of(A, 6L), Map.of(A, 5L));

        assertEquals(new OriginState(5, 6, seen), waiting.origins().get(A));
        assertTrue(waiting.ready(seen.plus(MAX_LAG)));
        assertFalse(waiting.ready(seen.plus(MAX_LAG).plusMillis(1)));
        assertTrue(waiting.caughtUp(), "the starting catch-up stays finished");

        clock.advance(30);
        ReplicationState applied = tracker.record(PEER, Map.of(A, 6L), Map.of(A, 6L));
        assertTrue(applied.ready(clock.instant()));
    }

    @Test
    void theLagIsThatOfTheOldestMissingVersion() {
        tracker.record(PEER, Map.of(A, 5L), Map.of(A, 5L));
        Instant firstSeen = clock.advance(1);
        tracker.record(PEER, Map.of(A, 6L), Map.of(A, 5L));
        Instant secondSeen = clock.advance(4);
        tracker.record(PEER, Map.of(A, 8L), Map.of(A, 5L));
        assertEquals(Duration.ofSeconds(6), tracker.state().lag(firstSeen.plusSeconds(6)));

        clock.advance(1);
        ReplicationState partly = tracker.record(PEER, Map.of(A, 8L), Map.of(A, 6L));

        assertEquals(secondSeen, partly.origins().get(A).waitingSince());
        assertEquals(Duration.ofSeconds(2), partly.lag(secondSeen.plusSeconds(2)));
    }

    @Test
    void theLagKeepsGrowingWhileNoRoundCompletes() {
        tracker.record(PEER, Map.of(A, 5L), Map.of(A, 5L));
        Instant seen = clock.advance(1);
        ReplicationState state = tracker.record(PEER, Map.of(A, 6L), Map.of(A, 5L));

        assertEquals(Duration.ofMinutes(5), state.lag(seen.plus(Duration.ofMinutes(5))));
    }

    @Test
    void versionsThatOnlyAnUnreachablePeerHoldsAreNotRequired() {
        tracker.record(PEER, Map.of(A, 5L, B, 2L), Map.of(A, 5L, B, 2L));
        clock.advance(1);
        tracker.record(PEER, Map.of(A, 9L, B, 4L), Map.of(A, 5L, B, 2L));

        clock.advance(20);
        ReplicationState state = tracker.record(PEER, Map.of(A, 7L), Map.of(A, 7L, B, 2L));

        assertEquals(Map.of(A, new OriginState(7, 7, null), B, new OriginState(2, 0, null)), state.origins());
        assertTrue(state.ready(clock.instant()));
    }

    /** A clock that only moves when the test says so. */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        /** Moves the clock {@code seconds} forward and returns the new time. */
        Instant advance(long seconds) {
            now = now.plusSeconds(seconds);
            return now;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
