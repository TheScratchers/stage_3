package com.thescratchers.searchengine.indexer.architecture.ports;

import com.thescratchers.searchengine.indexer.architecture.model.BookContent;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;

import java.io.IOException;

/**
 * Reads the stored text of a book. The Indexing operations never open files themselves, so the
 * documents can live on the local disk, on a shared volume or on another node.
 */
public interface DocumentReader {

    /**
     * Returns the header and body of the book stored at {@code files}.
     *
     * @throws IOException if the document is missing or cannot be read
     */
    BookContent read(BookFiles files) throws IOException;
}
