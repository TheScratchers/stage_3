package com.thescratchers.searchengine.indexer.architecture.model;

import java.nio.file.Path;
import java.util.List;

/**
 * Location of a book that the Crawler Service has marked as available.
 *
 * @param bookId     Project Gutenberg id
 * @param headerFile header file written by the Crawler Service, or {@code null} when it was stored
 *                   on another node
 * @param bodyFile   body file written by the Crawler Service, or {@code null} when it was stored
 *                   on another node
 * @param locations  crawlers ({@code host:port}) that hold a replica of the book
 *                   (documents/cluster.md, section 7.2); empty when unknown
 */
public record BookFiles(int bookId, Path headerFile, Path bodyFile, List<String> locations) {

    public BookFiles {
        locations = locations == null ? List.of() : List.copyOf(locations);
    }

    /** A book stored at local paths, with no known replicas. */
    public BookFiles(int bookId, Path headerFile, Path bodyFile) {
        this(bookId, headerFile, bodyFile, List.of());
    }
}
