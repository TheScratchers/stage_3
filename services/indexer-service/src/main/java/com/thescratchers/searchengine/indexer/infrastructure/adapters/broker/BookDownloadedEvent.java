package com.thescratchers.searchengine.indexer.infrastructure.adapters.broker;

import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;

import java.nio.file.Path;
import java.util.List;

/**
 * Payload of the {@code BookDownloaded} event that the Crawler Service publishes on the
 * {@code books.downloaded} queue (see {@code documents/contracts.md}, section 4).
 *
 * @param event      constant {@code "BookDownloaded"}
 * @param version    payload version (1)
 * @param bookId     the book whose files are complete in the datalake
 * @param headerPath header file on the node that stored it, or {@code null}
 * @param bodyPath   body file on the node that stored it, or {@code null}
 * @param ingestedAt ingestion time, ISO-8601 UTC
 * @param taskId     task that ingested the book (cluster contract, section 10), or {@code null}
 * @param locations  crawlers ({@code host:port}) that hold the book (cluster contract, section 7.2),
 *                   or {@code null}
 */
public record BookDownloadedEvent(String event, int version, int bookId, String headerPath, String bodyPath,
                                  String ingestedAt, String taskId, List<String> locations) {

    /** Value of {@link #event()} for this event type. */
    public static final String NAME = "BookDownloaded";

    /** Payload version understood by this consumer. */
    public static final int VERSION = 1;

    /**
     * Checks that the event can be processed.
     *
     * @throws IllegalArgumentException if the name or version is unexpected, the id is not positive
     *                                  or the event says neither the paths nor the locations of the book
     */
    public void validate() {
        if (!NAME.equals(event) || version != VERSION) {
            throw new IllegalArgumentException("not a BookDownloaded v" + VERSION + " event: " + event + " v" + version);
        }
        if (bookId <= 0) {
            throw new IllegalArgumentException("BookDownloaded event without a valid book_id");
        }
        if (!hasPaths() && (locations == null || locations.isEmpty())) {
            throw new IllegalArgumentException("BookDownloaded event of book " + bookId + " without paths or locations");
        }
    }

    private boolean hasPaths() {
        return headerPath != null && !headerPath.isBlank() && bodyPath != null && !bodyPath.isBlank();
    }

    /** Where the book can be read: its paths, when given, and its locations. */
    public BookFiles files() {
        return new BookFiles(bookId,
                hasPaths() ? Path.of(headerPath) : null,
                hasPaths() ? Path.of(bodyPath) : null, locations);
    }
}
