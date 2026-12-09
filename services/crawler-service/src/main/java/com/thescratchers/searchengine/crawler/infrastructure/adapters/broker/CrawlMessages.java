package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;

/**
 * Format of the {@code crawl.requests} queue:
 * {@code {"event":"CrawlRequested","version":1,"book_id":1342,"task_id":"..."}}.
 */
final class CrawlMessages {

    /** Queue shared by every crawler of the cluster. */
    static final String QUEUE = "crawl.requests";

    private static final String EVENT = "CrawlRequested";
    private static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();

    private CrawlMessages() {
    }

    static String toJson(CrawlRequest request) {
        return GSON.toJson(new Payload(EVENT, VERSION, request.bookId(), request.taskId()));
    }

    /** @throws IllegalArgumentException if {@code json} is not a valid {@code CrawlRequested} message */
    static CrawlRequest fromJson(String json) {
        Payload payload;
        try {
            payload = GSON.fromJson(json, Payload.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a CrawlRequested message: " + json, e);
        }
        if (payload == null || !EVENT.equals(payload.event) || payload.bookId <= 0
                || payload.taskId == null || payload.taskId.isBlank()) {
            throw new IllegalArgumentException("not a CrawlRequested message: " + json);
        }
        return new CrawlRequest(payload.bookId, payload.taskId);
    }

    /** Message group of a book: every request for the same book goes to one crawler at a time. */
    static String groupOf(int bookId) {
        return "book-" + bookId;
    }

    private record Payload(String event, int version, int bookId, String taskId) {
    }
}
