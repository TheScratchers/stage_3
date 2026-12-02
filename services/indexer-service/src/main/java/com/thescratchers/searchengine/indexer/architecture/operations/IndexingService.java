package com.thescratchers.searchengine.indexer.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.indexer.architecture.domain.BookNotAvailableException;
import com.thescratchers.searchengine.indexer.architecture.domain.RebuildInProgressException;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;
import com.thescratchers.searchengine.indexer.architecture.model.IndexStatus;
import com.thescratchers.searchengine.indexer.architecture.model.RebuildResult;
import com.thescratchers.searchengine.indexer.architecture.ports.BookSource;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexListener;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Administrative operations of the Indexer Service: re-index one book, rebuild the whole index
 * and report its status.
 *
 * <p>Books are located through the {@link BookSource} port and indexed by {@link BookIndexer}, one
 * atomic write per book, so the Search Service always sees each book either in its previous or in
 * its new version. Thread-safe: the only mutable state is the flag that prevents two rebuilds from
 * running at the same time in this process. It does not coordinate replicas, but concurrent
 * rebuilds in different processes are harmless because indexing a book is idempotent.
 */
public final class IndexingService {

    private static final Logger LOG = LoggerFactory.getLogger(IndexingService.class);

    private final BookSource source;
    private final BookIndexer indexer;
    private final IndexStore index;
    private final IndexListener listener;
    private final AtomicBoolean rebuilding = new AtomicBoolean(false);

    /**
     * Creates the service over the given book source, indexer and index.
     *
     * @param listener notified after each book is committed ({@link IndexListener#NONE} for none)
     */
    public IndexingService(BookSource source, BookIndexer indexer, IndexStore index, IndexListener listener) {
        this.source = source;
        this.indexer = indexer;
        this.index = index;
        this.listener = listener;
    }

    /**
     * Indexes (or re-indexes) one available book, replacing its previous version.
     *
     * @throws BookNotAvailableException if the Crawler Service has not made the book available
     * @throws IOException               if its files cannot be read
     * @throws StorageException          if the book source or the index cannot be accessed
     */
    public IndexResult update(int bookId) throws BookNotAvailableException, IOException, StorageException {
        BookFiles files = source.find(bookId).orElseThrow(() -> new BookNotAvailableException(bookId));
        IndexResult result = indexer.index(files);
        listener.onIndexed(result);
        return result;
    }

    /**
     * Rebuilds the index from every book available in the datalake: each one is re-indexed in its
     * own transaction, and then indexed books that are no longer available are removed. The final
     * state equals an index built from scratch, but Search never sees an empty index meanwhile. A
     * book that fails is logged, reported and keeps its previous version; the others go on.
     *
     * <p>The list of available books is a snapshot taken at the start, so books ingested and indexed
     * while the rebuild runs are missing from it. The clean-up therefore removes a book only if it is
     * still unavailable when it is about to be removed <em>and</em> it was last indexed before the
     * rebuild started (checked atomically by {@link IndexStore#deleteBookIndexedBefore}); a
     * concurrent, newer update is never undone.
     *
     * @throws RebuildInProgressException if this process is already rebuilding
     * @throws StorageException           if the list of books cannot be read or a book cannot be removed
     */
    public RebuildResult rebuild() throws RebuildInProgressException, StorageException {
        if (!rebuilding.compareAndSet(false, true)) {
            throw new RebuildInProgressException();
        }
        try {
            long start = System.nanoTime();
            Instant startedAt = Instant.now();
            List<BookFiles> available = source.listAvailable();
            Set<Integer> availableIds = new HashSet<>();
            List<Integer> failed = new ArrayList<>();
            for (BookFiles files : available) {
                availableIds.add(files.bookId());
                try {
                    listener.onIndexed(indexer.index(files));
                } catch (IOException | StorageException e) {
                    LOG.warn("Rebuild could not index book {}: {}", files.bookId(), e.getMessage());
                    failed.add(files.bookId());
                }
            }
            int removed = removeUnavailableBooks(availableIds, startedAt);
            RebuildResult result = new RebuildResult(available.size() - failed.size(), List.copyOf(failed),
                    removed, Duration.ofNanos(System.nanoTime() - start));
            LOG.info("Rebuild finished: {} books indexed, {} failed, {} removed in {} ms", result.booksProcessed(),
                    failed.size(), removed, result.elapsed().toMillis());
            return result;
        } finally {
            rebuilding.set(false);
        }
    }

    /**
     * Removes the indexed books that were not in the snapshot, are still not available and have not
     * been indexed since {@code startedAt}.
     */
    private int removeUnavailableBooks(Set<Integer> snapshot, Instant startedAt) throws StorageException {
        int removed = 0;
        for (int bookId : index.bookIds()) {
            boolean stale = !snapshot.contains(bookId) && source.find(bookId).isEmpty();
            if (stale && index.deleteBookIndexedBefore(bookId, startedAt)) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Returns the number of indexed books, the time of the last change and the size of the index.
     *
     * @throws StorageException if the index cannot be read
     */
    public IndexStatus status() throws StorageException {
        return new IndexStatus(index.countBooks(), index.lastUpdate().orElse(null), index.sizeBytes());
    }
}
