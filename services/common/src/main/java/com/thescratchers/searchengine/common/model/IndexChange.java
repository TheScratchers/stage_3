package com.thescratchers.searchengine.common.model;

import java.util.Map;
import java.util.Objects;

/**
 * The latest change of one book within an index origin, with everything a copy needs to apply it
 * (documents/cluster.md, section 9.1).
 *
 * @param indexVersion version of the change within its origin (1, 2, 3, ...)
 * @param type         upsert or delete
 * @param indexedAt    time of the change, ISO-8601 UTC; it decides conflicts between origins
 * @param book         the book; for a delete only {@link BookRecord#bookId()} is set
 * @param postings     term frequencies of the book for an upsert, {@code null} for a delete
 */
public record IndexChange(long indexVersion, ChangeType type, String indexedAt, BookRecord book,
                          Map<String, Integer> postings) {

    public IndexChange {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(indexedAt, "indexedAt");
        Objects.requireNonNull(book, "book");
        postings = postings == null ? null : Map.copyOf(postings);
    }

    /** A removal of {@code bookId}. */
    public static IndexChange delete(long indexVersion, String indexedAt, int bookId) {
        return new IndexChange(indexVersion, ChangeType.DELETE, indexedAt,
                new BookRecord(bookId, null, null, null, null), null);
    }
}
