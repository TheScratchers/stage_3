package com.thescratchers.searchengine.indexer.architecture.model;

/**
 * Text of a book as the Crawler Service stored it.
 *
 * @param header Project Gutenberg header (title, author, language, release date...)
 * @param body   text between the START and END markers
 */
public record BookContent(String header, String body) {
}
