package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.indexer.architecture.model.BookContent;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.ports.DocumentReader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * {@link DocumentReader} over the datalake files written by the Crawler Service, read as UTF-8
 * from the paths recorded in the ingestion log or announced in the {@code BookDownloaded} event.
 */
public final class FileSystemDocumentReader implements DocumentReader {

    @Override
    public BookContent read(BookFiles files) throws IOException {
        return new BookContent(readFile(files.headerFile(), "Header"), readFile(files.bodyFile(), "Body"));
    }

    private static String readFile(Path file, String kind) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException(kind + " file not found: " + file.toAbsolutePath());
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
