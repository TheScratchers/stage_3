package com.thescratchers.searchengine.indexer.architecture.model;

/**
 * Summary of an indexed book.
 *
 * @param bookId        Project Gutenberg id
 * @param distinctTerms number of different terms, i.e. postings stored for the book
 * @param totalTokens   number of tokens in the body
 * @param version       version of the committed change in Design A, or {@code null} when the index does
 *                      not number its changes (Design B)
 */
public record IndexResult(int bookId, int distinctTerms, int totalTokens, IndexVersion version) {

    /** A result without a version. */
    public IndexResult(int bookId, int distinctTerms, int totalTokens) {
        this(bookId, distinctTerms, totalTokens, null);
    }
}
