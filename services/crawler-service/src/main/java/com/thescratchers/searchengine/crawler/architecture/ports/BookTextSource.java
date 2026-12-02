package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;

/** Where the raw text of a book comes from (Project Gutenberg in production, a local copy in tests). */
public interface BookTextSource {

    /**
     * Returns the complete raw text of {@code bookId}, header and license included.
     *
     * @throws DownloadException {@code NOT_FOUND} if the book does not exist, {@code UPSTREAM_ERROR}
     *                           if the source fails, times out or cannot be reached
     */
    String fetch(int bookId) throws DownloadException;
}
