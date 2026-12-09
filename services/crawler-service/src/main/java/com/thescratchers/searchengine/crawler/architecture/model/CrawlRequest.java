package com.thescratchers.searchengine.crawler.architecture.model;

/**
 * A book waiting in the distributed crawl work queue.
 *
 * @param bookId Project Gutenberg book id
 * @param taskId identifier of the crawl task, kept in the logs of every attempt
 */
public record CrawlRequest(int bookId, String taskId) {
}
