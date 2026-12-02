package com.thescratchers.searchengine.indexer.architecture.domain;

/** Thrown when a book is asked to be indexed but the Crawler Service has not made it available. */
public final class BookNotAvailableException extends Exception {

    /** Creates the exception for {@code bookId}. */
    public BookNotAvailableException(int bookId) {
        super("book " + bookId + " is not available in the datalake");
    }
}
