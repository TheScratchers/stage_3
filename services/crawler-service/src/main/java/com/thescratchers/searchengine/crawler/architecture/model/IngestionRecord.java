package com.thescratchers.searchengine.crawler.architecture.model;

import java.time.Instant;
import java.util.List;

/**
 * An entry in {@code datalake/ingestion.db} tracking whether a book is available or failed.
 *
 * @param bookId     Project Gutenberg id
 * @param status     {@code 'available'} or {@code 'failed'}
 * @param headerPath relative path to {@code <id>.header.txt} in the datalake, or {@code null} on failure
 * @param bodyPath   relative path to {@code <id>.body.txt} in the datalake, or {@code null} on failure
 * @param ingestedAt instant the record was created or updated
 * @param locations  crawlers ({@code host:port}) known to hold the book; empty when unknown
 *                   (documents/cluster.md, section 7.2)
 */
public record IngestionRecord(
        int bookId,
        String status,
        String headerPath,
        String bodyPath,
        Instant ingestedAt,
        List<String> locations
) {
    public static final String STATUS_AVAILABLE = "available";
    public static final String STATUS_FAILED = "failed";

    public IngestionRecord {
        locations = locations == null ? List.of() : List.copyOf(locations);
    }

    public IngestionRecord(int bookId, String status, String headerPath, String bodyPath, Instant ingestedAt) {
        this(bookId, status, headerPath, bodyPath, ingestedAt, List.of());
    }

    public boolean isAvailable() {
        return STATUS_AVAILABLE.equalsIgnoreCase(status);
    }
}
