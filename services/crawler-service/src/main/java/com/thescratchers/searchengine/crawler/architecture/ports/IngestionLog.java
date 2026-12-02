package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Record of which books are available in the datalake (and where) or have failed. The Indexer
 * Service treats a book as ready to be indexed only once it is recorded here as available.
 */
public interface IngestionLog {

    /** Records {@code bookId} as available with the locations of its documents. */
    void recordAvailable(int bookId, String headerPath, String bodyPath, Instant ingestedAt) throws StorageException;

    /**
     * Records a failed attempt for {@code bookId}, unless the book is already available: a failure
     * must never hide documents that another attempt has stored.
     *
     * @return {@code true} if the failure was recorded, {@code false} if the book stays available
     */
    boolean recordFailed(int bookId, Instant attemptedAt) throws StorageException;

    /** Returns the record of {@code bookId}, if any. */
    Optional<IngestionRecord> findById(int bookId) throws StorageException;

    /** Returns the ids of every available book, in ascending order. */
    List<Integer> listAvailable() throws StorageException;
}
