package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;

/**
 * Work queue shared by every crawler of the cluster. Each request is handed to one crawler at a
 * time, which acknowledges it only once the book is stored and announced; otherwise it is retried.
 */
public interface CrawlQueue {

    /**
     * Adds {@code request} to the queue as a persistent message.
     *
     * @throws EventPublicationException if the queue does not accept it
     */
    void submit(CrawlRequest request) throws EventPublicationException;
}
