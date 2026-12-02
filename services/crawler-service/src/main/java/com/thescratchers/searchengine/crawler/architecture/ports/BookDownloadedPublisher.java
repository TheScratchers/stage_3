package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;

/** Announces to the Indexer Service that a book is complete in the datalake. */
public interface BookDownloadedPublisher {

    /**
     * Hands {@code event} to the broker as a persistent message.
     *
     * @throws EventPublicationException if the broker does not accept it
     */
    void publish(BookDownloadedEvent event) throws EventPublicationException;
}
