package com.thescratchers.searchengine.indexer.architecture.model;

import java.nio.file.Path;

/**
 * Location in the datalake of a book that the Crawler Service has marked as available.
 *
 * @param bookId     Project Gutenberg id
 * @param headerFile header file written by the Crawler Service
 * @param bodyFile   body file written by the Crawler Service
 */
public record BookFiles(int bookId, Path headerFile, Path bodyFile) {
}
