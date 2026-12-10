package com.thescratchers.searchengine.crawler.architecture.domain;

/**
 * Fewer nodes than {@code DATALAKE_REPLICAS} could store a book (documents/cluster.md, section 7.2).
 * The book is not recorded as available nor announced, so a retry stores it again.
 */
public class ReplicationException extends Exception {

    public ReplicationException(String message) {
        super(message);
    }
}
