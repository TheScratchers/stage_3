package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.crawler.architecture.model.SplitBook;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;

import java.io.IOException;
import java.time.Instant;

/** Durable storage of the downloaded books, read later by the Indexer Service. */
public interface Datalake {

    /**
     * Stores the header and body of {@code bookId}, replacing any previous copy. When it returns,
     * both documents are complete; a failure never leaves a half-written document behind.
     *
     * @throws IOException if the documents cannot be written
     */
    StoredBook store(int bookId, SplitBook book, Instant ingestedAt) throws IOException;
}
