package com.thescratchers.searchengine.crawler.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.model.SplitBook;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;
import com.thescratchers.searchengine.crawler.architecture.ports.Datalake;
import com.thescratchers.searchengine.crawler.architecture.ports.IngestionLog;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The datalake of this node as other nodes see it (documents/cluster.md, section 7.2): which books
 * it holds, their text, and storing a replica sent by another crawler.
 *
 * <p>It works on this node's own {@link IngestionLog}, never on the shared view, so a node never
 * answers for a book it does not hold.
 */
public final class DocumentService {

    /** Part of a stored document. */
    public enum Part { HEADER, BODY }

    private final IngestionLog localLog;
    private final Datalake datalake;

    public DocumentService(IngestionLog localLog, Datalake datalake) {
        this.localLog = Objects.requireNonNull(localLog, "localLog");
        this.datalake = Objects.requireNonNull(datalake, "datalake");
    }

    /** The record of {@code bookId} if this node holds it. */
    public Optional<IngestionRecord> find(int bookId) throws StorageException {
        return localLog.findById(bookId).filter(IngestionRecord::isAvailable);
    }

    /** Every book this node holds, in ascending order of id. */
    public List<IngestionRecord> list() throws StorageException {
        return localLog.listAvailableRecords();
    }

    /** The text of one part of {@code bookId}, if this node holds it. */
    public Optional<String> read(int bookId, Part part) throws StorageException, IOException {
        Optional<IngestionRecord> record = find(bookId);
        if (record.isEmpty()) {
            return Optional.empty();
        }
        String path = part == Part.HEADER ? record.get().headerPath() : record.get().bodyPath();
        return path == null ? Optional.empty() : datalake.read(path);
    }

    /**
     * Stores a replica of {@code bookId} sent by another crawler and records it as available here,
     * with {@code locations}. Storing the same book again replaces it.
     */
    public void storeReplica(int bookId, SplitBook book, Instant ingestedAt, List<String> locations)
            throws IOException, StorageException {
        if (bookId <= 0) {
            throw new IllegalArgumentException("book_id must be a positive integer but was " + bookId);
        }
        StoredBook stored = datalake.store(bookId, book, ingestedAt);
        localLog.recordAvailable(bookId, stored.headerFile().toAbsolutePath().normalize().toString(),
                stored.bodyFile().toAbsolutePath().normalize().toString(), ingestedAt, locations);
    }
}
