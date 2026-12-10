package com.thescratchers.searchengine.search.architecture.domain;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.Objects;

/**
 * Decides which of two changes of the same book a Design A index copy keeps
 * (documents/cluster.md, section 9.1, "Conflicts").
 *
 * <p>The later {@code indexed_at} wins; on equal times the greater {@code index_origin} wins; on
 * equal origins the greater {@code index_version} (the later commit of that origin) wins. This is
 * a total order over the changes, so every copy keeps the same change whatever order it pulls the
 * origins in. The same rule applies within one origin: preferring the greater version there
 * regardless of time would make the order depend on which change is compared first, and copies
 * could diverge if a node clock stepped back (which section 9.1 rules out by requiring NTP).
 */
public final class ChangeOrder {

    /** Orders changes from the one that loses to the one that wins. */
    public static final Comparator<Stamp> ORDER = Comparator.comparing(Stamp::indexedAt)
            .thenComparing(Stamp::origin)
            .thenComparingLong(Stamp::version);

    private ChangeOrder() {
    }

    /**
     * Whether {@code candidate} replaces {@code current} in a copy. The same change seen twice
     * (from its origin and from another copy) does not replace itself, so applying it is a no-op.
     *
     * @param candidate the change being applied
     * @param current   the change the copy holds for the same book, or {@code null} if none
     */
    public static boolean replaces(Stamp candidate, Stamp current) {
        Objects.requireNonNull(candidate, "candidate");
        return current == null || ORDER.compare(candidate, current) > 0;
    }

    /**
     * What identifies a change for conflict resolution.
     *
     * @param origin    the {@code index_origin} that made the change
     * @param version   its {@code index_version} within the origin
     * @param indexedAt its {@code indexed_at}
     */
    public record Stamp(String origin, long version, Instant indexedAt) {

        public Stamp {
            Objects.requireNonNull(origin, "origin");
            Objects.requireNonNull(indexedAt, "indexedAt");
        }

        /**
         * Builds a stamp from the wire form of {@code indexed_at}. It is parsed rather than compared
         * as text because {@link Instant#toString()} omits a zero fraction, so {@code ...:00Z}
         * sorts after {@code ...:00.5Z} as a string although it is earlier.
         *
         * @throws IllegalArgumentException if {@code indexedAt} is not an ISO-8601 instant
         */
        public static Stamp of(String origin, long version, String indexedAt) {
            Objects.requireNonNull(indexedAt, "indexedAt");
            try {
                return new Stamp(origin, version, Instant.parse(indexedAt));
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("indexed_at is not an ISO-8601 instant: " + indexedAt, e);
            }
        }
    }
}
