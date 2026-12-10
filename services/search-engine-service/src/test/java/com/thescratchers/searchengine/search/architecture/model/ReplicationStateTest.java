package com.thescratchers.searchengine.search.architecture.model;

import com.thescratchers.searchengine.search.architecture.model.ReplicationState.OriginState;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The readiness rule of a Design A copy (documents/cluster.md, section 9.1). */
class ReplicationStateTest {

    private static final Instant T0 = Instant.parse("2026-12-10T12:00:00Z");
    private static final Duration MAX_LAG = Duration.ofSeconds(10);

    private static ReplicationState state(boolean caughtUp, Instant lastRound, Map<String, OriginState> origins) {
        return new ReplicationState(T0, caughtUp, origins, lastRound, MAX_LAG);
    }

    @Test
    void aCopyThatHasNotCompletedARoundIsNotReady() {
        ReplicationState state = state(false, null, Map.of());

        assertFalse(state.ready(T0.plusSeconds(1)));
        assertEquals("index copy has not completed a pull round yet", state.notReadyReason(T0).orElseThrow());
    }

    @Test
    void anEmptyCopyWithNoAnsweringPeerStaysNotReady() {
        ReplicationState state = state(false, T0.plusSeconds(1), Map.of());

        assertEquals("index copy is empty and no peer has answered", state.notReadyReason(T0.plusSeconds(60)).orElseThrow());
    }

    @Test
    void aCopyWithDataButNoAnsweringPeerDoesNotSayItIsEmpty() {
        ReplicationState state = state(false, T0.plusSeconds(1), Map.of("n1-w1:a", new OriginState(42, 0, null)));

        assertEquals("no peer has answered yet", state.notReadyReason(T0.plusSeconds(2)).orElseThrow());
    }

    @Test
    void whileStartingItNamesTheOriginThatIsFurthestBehind() {
        ReplicationState state = state(false, T0.plusSeconds(1), Map.of(
                "n1-w1:a", new OriginState(41, 42, T0),
                "n2-w1:b", new OriginState(10, 10, null)));

        assertEquals("index version 41 < 42 of origin n1-w1:a, still catching up",
                state.notReadyReason(T0.plusSeconds(1)).orElseThrow());
    }

    @Test
    void aCaughtUpCopyIsReadyWhileEveryMissingVersionHasWaitedLessThanTheMaximum() {
        ReplicationState state = state(true, T0.plusSeconds(1), Map.of("n1-w1:a", new OriginState(41, 42, T0)));

        assertTrue(state.ready(T0.plusSeconds(10)));
        assertTrue(state.notReadyReason(T0.plusSeconds(10)).isEmpty());
    }

    @Test
    void aCaughtUpCopyStopsBeingReadyWhenAVersionWaitsLongerThanTheMaximum() {
        ReplicationState state = state(true, T0.plusSeconds(1), Map.of("n1-w1:a", new OriginState(41, 42, T0)));

        assertFalse(state.ready(T0.plusSeconds(11)));
        assertEquals("index version 41 < 42 of origin n1-w1:a, waiting for more than 10 s",
                state.notReadyReason(T0.plusSeconds(11)).orElseThrow());
    }

    @Test
    void aCaughtUpCopyWithNothingMissingIsReadyWhateverTheTime() {
        ReplicationState state = state(true, T0.plusSeconds(1), Map.of("n1-w1:a", new OriginState(42, 42, null)));

        assertTrue(state.ready(T0.plusSeconds(3600)));
    }
}
