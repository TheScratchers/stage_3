package com.thescratchers.searchengine.search.architecture.domain;

import com.thescratchers.searchengine.search.architecture.domain.ChangeOrder.Stamp;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeOrderTest {

    private static final String A = "indexer-1:aaaa";
    private static final String B = "indexer-2:bbbb";

    @Test
    void anyChangeReplacesNothing() {
        assertTrue(ChangeOrder.replaces(Stamp.of(A, 1, "2026-12-10T10:00:00Z"), null));
    }

    @Test
    void theLaterIndexedAtWinsWhateverTheOrigin() {
        Stamp earlier = Stamp.of(B, 7, "2026-12-10T10:00:00Z");
        Stamp later = Stamp.of(A, 1, "2026-12-10T10:00:01Z");

        assertTrue(ChangeOrder.replaces(later, earlier));
        assertFalse(ChangeOrder.replaces(earlier, later));
    }

    @Test
    void equalTimesAreBrokenByTheGreaterOrigin() {
        Stamp fromA = Stamp.of(A, 5, "2026-12-10T10:00:00Z");
        Stamp fromB = Stamp.of(B, 1, "2026-12-10T10:00:00Z");

        assertTrue(ChangeOrder.replaces(fromB, fromA));
        assertFalse(ChangeOrder.replaces(fromA, fromB));
    }

    @Test
    void equalTimesWithinOneOriginAreBrokenByTheGreaterVersion() {
        Stamp first = Stamp.of(A, 3, "2026-12-10T10:00:00Z");
        Stamp second = Stamp.of(A, 4, "2026-12-10T10:00:00Z");

        assertTrue(ChangeOrder.replaces(second, first));
        assertFalse(ChangeOrder.replaces(first, second));
    }

    @Test
    void timeDecidesEvenWithinOneOrigin() {
        Stamp newerVersionOlderClock = Stamp.of(A, 4, "2026-12-10T09:59:59Z");
        Stamp olderVersion = Stamp.of(A, 3, "2026-12-10T10:00:00Z");

        assertFalse(ChangeOrder.replaces(newerVersionOlderClock, olderVersion));
    }

    @Test
    void theSameChangeSeenTwiceDoesNotReplaceItself() {
        Stamp change = Stamp.of(A, 2, "2026-12-10T10:00:00.5Z");

        assertFalse(ChangeOrder.replaces(Stamp.of(A, 2, "2026-12-10T10:00:00.500Z"), change));
    }

    @Test
    void comparesTimesAsInstantsNotAsText() {
        // As strings "...:00Z" > "...:00.5Z" ('Z' sorts after '.'), although it is half a second earlier.
        Stamp wholeSecond = Stamp.of(A, 1, "2026-12-10T10:00:00Z");
        Stamp halfSecondLater = Stamp.of(A, 2, "2026-12-10T10:00:00.5Z");

        assertTrue(ChangeOrder.replaces(halfSecondLater, wholeSecond));
        assertFalse(ChangeOrder.replaces(wholeSecond, halfSecondLater));
    }

    @Test
    void everyApplyOrderKeepsTheSameWinner() {
        List<Stamp> changes = new ArrayList<>(List.of(
                Stamp.of(A, 1, "2026-12-10T10:00:00Z"),
                Stamp.of(B, 1, "2026-12-10T10:00:00Z"),
                Stamp.of(A, 2, "2026-12-10T10:00:02Z"),
                Stamp.of(B, 2, "2026-12-10T10:00:02Z"),
                Stamp.of("indexer-3:cccc", 9, "2026-12-10T10:00:01.999Z")));
        Stamp expected = Stamp.of(B, 2, "2026-12-10T10:00:02Z");
        Random random = new Random(42);

        for (int run = 0; run < 200; run++) {
            Collections.shuffle(changes, random);
            Stamp kept = null;
            for (Stamp change : changes) {
                if (ChangeOrder.replaces(change, kept)) {
                    kept = change;
                }
            }
            assertEquals(expected, kept);
        }
    }

    @Test
    void rejectsAnIndexedAtThatIsNotAnInstant() {
        assertThrows(IllegalArgumentException.class, () -> Stamp.of(A, 1, "2026-12-10 10:00"));
    }
}
