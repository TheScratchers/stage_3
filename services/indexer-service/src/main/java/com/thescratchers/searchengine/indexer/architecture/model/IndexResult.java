package com.thescratchers.searchengine.indexer.architecture.model;

/**
 * Summary of an indexed book.
 *
 * @param bookId        Project Gutenberg id
 * @param distinctTerms number of different terms, i.e. postings stored for the book
 * @param totalTokens   number of tokens in the body
 */
public record IndexResult(int bookId, int distinctTerms, int totalTokens) {
}
