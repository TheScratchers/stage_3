package com.thescratchers.searchengine.indexer.architecture.ports;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;

import java.util.List;
import java.util.Optional;

/**
 * Tells the Indexer Service which books are ready to be indexed and where their files are. A book
 * is ready only once the Crawler Service has stored it completely.
 *
 * <p>Used by the administrative endpoints, which receive only a book id. Books announced through
 * {@code BookDownloaded} events carry their paths in the event and do not need this lookup.
 */
public interface BookSource {

    /** Returns the files of {@code bookId} if it is available for indexing, or empty otherwise. */
    Optional<BookFiles> find(int bookId) throws StorageException;

    /** Returns every book available for indexing, ordered by book id. */
    List<BookFiles> listAvailable() throws StorageException;
}
