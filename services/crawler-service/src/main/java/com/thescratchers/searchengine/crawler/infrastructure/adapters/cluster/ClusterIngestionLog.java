package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.ports.IngestionLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Shared view of the ingestion log (documents/cluster.md, section 7.2): this node's log plus the
 * books that the crawlers of the other workers hold.
 *
 * <p>Writes go only to this node's log. A book that this node does not hold as available is looked
 * up on the other crawlers ({@code GET /documents/{book_id}}), so a book stored on any node is not
 * downloaded again; the record found has no local paths, only its locations. Listing merges every
 * crawler's {@code GET /documents}. A crawler that does not answer is skipped: every book is held
 * by {@code DATALAKE_REPLICAS} nodes, so another one still reports it.
 */
public final class ClusterIngestionLog implements IngestionLog {

    private static final Logger LOG = LoggerFactory.getLogger(ClusterIngestionLog.class);

    private final IngestionLog local;
    private final ConsulCatalog catalog;
    private final DocumentsClient client;
    private final String selfWorkerId;

    /** @param selfWorkerId worker of this crawler, which is never asked over HTTP */
    public ClusterIngestionLog(IngestionLog local, ConsulCatalog catalog, DocumentsClient client, String selfWorkerId) {
        this.local = Objects.requireNonNull(local, "local");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.client = Objects.requireNonNull(client, "client");
        this.selfWorkerId = Objects.requireNonNull(selfWorkerId, "selfWorkerId");
    }

    @Override
    public void recordAvailable(int bookId, String headerPath, String bodyPath, Instant ingestedAt,
                                List<String> locations) throws StorageException {
        local.recordAvailable(bookId, headerPath, bodyPath, ingestedAt, locations);
    }

    @Override
    public boolean recordFailed(int bookId, Instant attemptedAt) throws StorageException {
        return local.recordFailed(bookId, attemptedAt);
    }

    @Override
    public Optional<IngestionRecord> findById(int bookId) throws StorageException {
        Optional<IngestionRecord> own = local.findById(bookId);
        if (own.isPresent() && own.get().isAvailable()) {
            return own;
        }
        for (ConsulCatalog.Instance peer : peers()) {
            try {
                Optional<DocumentsClient.Document> found = client.find(peer.location(), bookId);
                if (found.isPresent()) {
                    return Optional.of(toRecord(found.get()));
                }
            } catch (IOException | RuntimeException e) {
                LOG.debug("Cannot ask {} for book {}: {}", peer.location(), bookId, e.getMessage());
            }
        }
        return own;
    }

    @Override
    public List<IngestionRecord> listAvailableRecords() throws StorageException {
        Map<Integer, IngestionRecord> merged = new TreeMap<>();
        for (IngestionRecord record : local.listAvailableRecords()) {
            merged.put(record.bookId(), record);
        }
        for (ConsulCatalog.Instance peer : peers()) {
            try {
                for (DocumentsClient.Document document : client.list(peer.location())) {
                    merged.merge(document.bookId(), toRecord(document), ClusterIngestionLog::withBothLocations);
                }
            } catch (IOException | RuntimeException e) {
                LOG.warn("Cannot list the books of {}: {}", peer.location(), e.getMessage());
            }
        }
        return List.copyOf(merged.values());
    }

    private List<ConsulCatalog.Instance> peers() {
        return catalog.passing("crawler").stream().filter(i -> !i.workerId().equals(selfWorkerId)).toList();
    }

    private static IngestionRecord toRecord(DocumentsClient.Document document) {
        return new IngestionRecord(document.bookId(), IngestionRecord.STATUS_AVAILABLE, null, null,
                Instant.parse(document.ingestedAt()), document.locations());
    }

    /** {@code kept} with the locations of {@code other} added. */
    private static IngestionRecord withBothLocations(IngestionRecord kept, IngestionRecord other) {
        Set<String> locations = new LinkedHashSet<>(kept.locations());
        locations.addAll(other.locations());
        return new IngestionRecord(kept.bookId(), kept.status(), kept.headerPath(), kept.bodyPath(), kept.ingestedAt(),
                new ArrayList<>(locations));
    }
}
