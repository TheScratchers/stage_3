package com.thescratchers.searchengine.indexer.architecture.ports;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.architecture.model.IndexVersion;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The inverted index that the Indexing Service writes and the Search Service reads: book metadata
 * and the frequency of every term in every book.
 *
 * <p>Implementations must be thread-safe and must apply each write atomically, so that a reader
 * sees every book either in its previous or in its new version.
 */
public interface IndexStore {

    /**
     * Stores a book and its term frequencies, replacing any previous version of the book.
     *
     * @return the version of the committed change in Design A, or empty when the store does not number
     *         its changes (Design B)
     */
    Optional<IndexVersion> indexBook(BookRecord book, Map<String, Integer> termFrequencies) throws StorageException;

    /**
     * Removes a book, but only if it was last indexed strictly before {@code cutoff}; the check and
     * the removal are atomic with respect to {@link #indexBook}.
     *
     * @return {@code true} if the book has been removed
     */
    boolean deleteBookIndexedBefore(int bookId, Instant cutoff) throws StorageException;

    /** Returns the ids of every indexed book, ordered by book id. */
    List<Integer> bookIds() throws StorageException;

    /** Returns the number of indexed books. */
    int countBooks() throws StorageException;

    /** Returns the time of the last committed change to the index, or empty if there has been none. */
    Optional<String> lastUpdate() throws StorageException;

    /** Returns the bytes the index occupies in its storage. */
    long sizeBytes() throws StorageException;
}
