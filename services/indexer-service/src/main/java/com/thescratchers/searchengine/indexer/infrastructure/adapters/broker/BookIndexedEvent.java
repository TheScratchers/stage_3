package com.thescratchers.searchengine.indexer.infrastructure.adapters.broker;

import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;

import java.time.Instant;

/**
 * Payload of the {@code BookIndexed} event that the Indexer Service publishes on the
 * {@code books.indexed} topic after committing a book (see {@code documents/contracts.md}, section 4).
 *
 * @param event     constant {@code "BookIndexed"}
 * @param version   payload version (1)
 * @param bookId    the book that has just been committed to the datamart
 * @param terms     number of distinct terms indexed for the book
 * @param indexedAt time after the commit, ISO-8601 UTC
 * @param taskId    task the book came from (cluster contract, section 10), or {@code null}
 * @param workerId  worker that indexed the book, or {@code null}
 */
public record BookIndexedEvent(String event, int version, int bookId, int terms, String indexedAt, String taskId,
                               String workerId) {

    /** Value of {@link #event()} for this event type. */
    public static final String NAME = "BookIndexed";

    /** Payload version published by this service. */
    public static final int VERSION = 1;

    /** Builds the event for a book that has just been committed. */
    public static BookIndexedEvent of(IndexResult result) {
        return of(result, null, null);
    }

    /** Builds the event for a book that {@code workerId} has just committed for task {@code taskId}. */
    public static BookIndexedEvent of(IndexResult result, String taskId, String workerId) {
        return new BookIndexedEvent(NAME, VERSION, result.bookId(), result.distinctTerms(), Instant.now().toString(),
                taskId, workerId);
    }
}
