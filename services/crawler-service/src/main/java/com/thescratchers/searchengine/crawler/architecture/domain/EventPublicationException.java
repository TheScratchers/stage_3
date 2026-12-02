package com.thescratchers.searchengine.crawler.architecture.domain;

/**
 * A {@code BookDownloaded} event could not be handed to the message broker. The book is stored and
 * recorded as available, so retrying the ingestion republishes the event without downloading again.
 */
public class EventPublicationException extends Exception {

    public EventPublicationException(String message, Throwable cause) {
        super(message, cause);
    }
}
