package com.thescratchers.searchengine.crawler.architecture.operations;

import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.ports.CrawlQueue;

import java.util.Objects;
import java.util.UUID;

/** Puts books in the distributed crawl work queue, each with a new task id. */
public final class CrawlScheduler {

    private final CrawlQueue queue;

    public CrawlScheduler(CrawlQueue queue) {
        this.queue = Objects.requireNonNull(queue, "queue");
    }

    /**
     * Queues {@code bookId} for any crawler of the cluster.
     *
     * @return the queued request, with its task id
     * @throws IllegalArgumentException  if {@code bookId <= 0}
     * @throws EventPublicationException if the queue does not accept it
     */
    public CrawlRequest schedule(int bookId) throws EventPublicationException {
        if (bookId <= 0) {
            throw new IllegalArgumentException("book_id must be a positive integer but was " + bookId);
        }
        CrawlRequest request = new CrawlRequest(bookId, UUID.randomUUID().toString());
        queue.submit(request);
        return request;
    }
}
