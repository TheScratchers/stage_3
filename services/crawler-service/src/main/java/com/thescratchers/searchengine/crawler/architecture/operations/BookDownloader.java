package com.thescratchers.searchengine.crawler.architecture.operations;

import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.domain.GutenbergText;
import com.thescratchers.searchengine.crawler.architecture.model.SplitBook;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;
import com.thescratchers.searchengine.crawler.architecture.ports.BookTextSource;
import com.thescratchers.searchengine.crawler.architecture.ports.Datalake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;

/**
 * Downloads a book through the {@link BookTextSource} port, splits it into header and body and
 * stores both through the {@link Datalake} port. When it returns, both documents are complete.
 *
 * <p>It is stateless and safe to call from several threads for different books.
 */
public final class BookDownloader {

    private static final Logger LOG = LoggerFactory.getLogger(BookDownloader.class);

    private final BookTextSource source;
    private final Datalake datalake;
    private final Clock clock;

    public BookDownloader(BookTextSource source, Datalake datalake, Clock clock) {
        this.source = source;
        this.datalake = datalake;
        this.clock = clock;
    }

    /**
     * Downloads and stores {@code bookId}.
     *
     * @throws IllegalArgumentException if {@code bookId} is not positive
     * @throws DownloadException        if the source does not provide a valid text for the book
     * @throws IOException              if the documents cannot be written to the datalake
     */
    public StoredBook download(int bookId) throws DownloadException, IOException {
        if (bookId <= 0) {
            throw new IllegalArgumentException("book id must be positive but was " + bookId);
        }
        long startNanos = System.nanoTime();
        SplitBook book = GutenbergText.split(bookId, source.fetch(bookId));
        StoredBook stored = datalake.store(bookId, book, Instant.now(clock));
        LOG.info("Book {} stored in {} ({} ms)", bookId, stored.directory(), (System.nanoTime() - startNanos) / 1_000_000);
        return stored;
    }
}
