package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.ports.BookSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@link BookSource} over the shared view of the ingestion log (documents/cluster.md, section 7.2):
 * the ingestion log of this node plus the books every crawler of the cluster holds.
 *
 * <p>A book not available on this node is looked up on the crawlers registered in Consul
 * ({@code GET /documents/{book_id}}) and read later from its locations. Listing merges every
 * crawler's {@code GET /documents}; a crawler that does not answer is skipped, since the other
 * nodes that hold its books still report them.
 */
public final class ClusterBookSource implements BookSource {

    private static final Logger LOG = LoggerFactory.getLogger(ClusterBookSource.class);

    private final BookSource local;
    private final ConsulCatalog catalog;
    private final DocumentsClient client;

    public ClusterBookSource(BookSource local, ConsulCatalog catalog, DocumentsClient client) {
        this.local = Objects.requireNonNull(local, "local");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public Optional<BookFiles> find(int bookId) throws StorageException {
        Optional<BookFiles> own = local.find(bookId);
        if (own.isPresent()) {
            return own;
        }
        for (ConsulCatalog.Instance crawler : catalog.passing("crawler")) {
            try {
                Optional<DocumentsClient.Document> found = client.find(crawler.location(), bookId);
                if (found.isPresent()) {
                    return Optional.of(new BookFiles(bookId, null, null, found.get().locations()));
                }
            } catch (IOException | RuntimeException e) {
                LOG.debug("Cannot ask {} for book {}: {}", crawler.location(), bookId, e.getMessage());
            }
        }
        return Optional.empty();
    }

    @Override
    public List<BookFiles> listAvailable() throws StorageException {
        Map<Integer, BookFiles> merged = new TreeMap<>();
        for (BookFiles files : local.listAvailable()) {
            merged.put(files.bookId(), files);
        }
        for (ConsulCatalog.Instance crawler : catalog.passing("crawler")) {
            try {
                for (DocumentsClient.Document document : client.list(crawler.location())) {
                    merged.merge(document.bookId(), new BookFiles(document.bookId(), null, null, document.locations()),
                            ClusterBookSource::withBothLocations);
                }
            } catch (IOException | RuntimeException e) {
                LOG.warn("Cannot list the books of {}: {}", crawler.location(), e.getMessage());
            }
        }
        return List.copyOf(merged.values());
    }

    /** {@code kept} with the locations of {@code other} added. */
    private static BookFiles withBothLocations(BookFiles kept, BookFiles other) {
        Set<String> locations = new LinkedHashSet<>(kept.locations());
        locations.addAll(other.locations());
        return new BookFiles(kept.bookId(), kept.headerFile(), kept.bodyFile(), new ArrayList<>(locations));
    }
}
