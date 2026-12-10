package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.indexer.architecture.model.BookContent;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.ports.DocumentReader;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link DocumentReader} for the cluster (documents/cluster.md, section 7.2): reads the book from the
 * local datalake when its files are on this node, and otherwise from the first of its locations
 * that answers ({@code GET /documents/{book_id}/header} and {@code /body} on that crawler).
 */
public final class ReplicatedDocumentReader implements DocumentReader {

    private final DocumentReader local;
    private final DocumentsClient client;

    public ReplicatedDocumentReader(DocumentReader local, DocumentsClient client) {
        this.local = Objects.requireNonNull(local, "local");
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public BookContent read(BookFiles files) throws IOException {
        if (files.headerFile() != null && files.bodyFile() != null
                && Files.isRegularFile(files.headerFile()) && Files.isRegularFile(files.bodyFile())) {
            return local.read(files);
        }
        List<String> failures = new ArrayList<>();
        for (String location : files.locations()) {
            try {
                return new BookContent(client.read(location, files.bookId(), DocumentsClient.HEADER),
                        client.read(location, files.bookId(), DocumentsClient.BODY));
            } catch (IOException e) {
                failures.add(location + ": " + e.getMessage());
            }
        }
        throw new IOException("Book " + files.bookId() + " is not on this node and no replica could be read"
                + (failures.isEmpty() ? " (no locations known)" : " " + failures));
    }
}
