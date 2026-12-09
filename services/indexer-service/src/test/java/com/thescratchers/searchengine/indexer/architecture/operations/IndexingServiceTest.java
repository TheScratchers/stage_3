package com.thescratchers.searchengine.indexer.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.IngestionLogFixture;
import com.thescratchers.searchengine.indexer.architecture.domain.BookNotAvailableException;
import com.thescratchers.searchengine.indexer.architecture.domain.RebuildInProgressException;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;
import com.thescratchers.searchengine.indexer.architecture.model.IndexStatus;
import com.thescratchers.searchengine.indexer.architecture.model.RebuildResult;
import com.thescratchers.searchengine.indexer.architecture.ports.BookSource;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexListener;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.FileSystemDocumentReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake.IngestionLogReader;
import com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart.SqliteDatamartStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexingServiceTest {

    @TempDir
    Path tempDir;

    private IngestionLogFixture log;
    private SqliteDatamartStore store;
    private IndexingService service;

    @BeforeEach
    void setUp() throws Exception {
        Path ingestionDb = tempDir.resolve("ingestion.db");
        log = new IngestionLogFixture(ingestionDb);
        store = new SqliteDatamartStore(tempDir.resolve("datamart.db"));
        service = new IndexingService(new IngestionLogReader(ingestionDb), new BookIndexer(new FileSystemDocumentReader(), store), store, IndexListener.NONE);
    }

    @Test
    void updateIndexesAnAvailableBook() throws Exception {
        log.available(1342);

        IndexResult result = service.update(1342);

        assertEquals(1342, result.bookId());
        assertTrue(store.booksForTerm("darcy").contains(1342));
    }

    @Test
    void updateOfABookThatIsNotAvailableFails() throws Exception {
        log.failed(5);

        assertThrows(BookNotAvailableException.class, () -> service.update(5));
        assertThrows(BookNotAvailableException.class, () -> service.update(999));
        assertEquals(0, store.countBooks());
    }

    @Test
    void rebuildIndexesEveryAvailableBookAndRemovesTheOthers() throws Exception {
        log.available(1342).available(11).failed(5);
        store.indexBook(new BookRecord(84, "Frankenstein", null, "en", 1993), Map.of("monster", 1));
        // A rebuild only removes books indexed strictly before it started, compared in milliseconds:
        // make sure the stale book does not share the millisecond in which the rebuild starts.
        Thread.sleep(5);

        RebuildResult result = service.rebuild();

        assertEquals(2, result.booksProcessed());
        assertEquals(List.of(), result.failedBooks());
        assertEquals(1, result.booksRemoved());
        assertEquals(List.of(11, 1342), store.bookIds());
    }

    @Test
    void rebuildIsIdempotent() throws Exception {
        log.available(1342).available(11);
        service.rebuild();
        int postings = store.countPostings(1342);

        RebuildResult again = service.rebuild();

        assertEquals(2, again.booksProcessed());
        assertEquals(0, again.booksRemoved());
        assertEquals(2, store.countBooks());
        assertEquals(postings, store.countPostings(1342));
    }

    @Test
    void rebuildReportsBooksWhoseFilesAreMissingAndGoesOn() throws Exception {
        log.available(1342).available(7, tempDir.resolve("7.header.txt"), tempDir.resolve("7.body.txt"));

        RebuildResult result = service.rebuild();

        assertEquals(1, result.booksProcessed());
        assertEquals(List.of(7), result.failedBooks());
        assertEquals(List.of(1342), store.bookIds());
    }

    @Test
    void rebuildKeepsABookIndexedWhileItWasRunning() throws Exception {
        log.available(1342);
        IngestionLogReader reader = new IngestionLogReader(tempDir.resolve("ingestion.db"));
        BookIndexer indexer = new BookIndexer(new FileSystemDocumentReader(), store);
        // The rebuild lists the available books; right after that, book 11 is ingested and indexed
        // through the event path, so it is missing from the rebuild's snapshot.
        BookSource racingSource = new BookSource() {
            @Override
            public Optional<BookFiles> find(int bookId) throws StorageException {
                return reader.find(bookId);
            }

            @Override
            public List<BookFiles> listAvailable() throws StorageException {
                List<BookFiles> snapshot = reader.listAvailable();
                try {
                    log.available(11);
                    BookFiles alice = reader.find(11).orElseThrow();
                    indexer.index(alice);
                } catch (IOException | SQLException e) {
                    throw new IllegalStateException(e);
                }
                return snapshot;
            }
        };
        IndexingService racing = new IndexingService(racingSource, indexer, store, IndexListener.NONE);

        RebuildResult result = racing.rebuild();

        assertEquals(0, result.booksRemoved());
        assertEquals(List.of(11, 1342), store.bookIds());
    }

    @Test
    void rebuildKeepsABookUpdatedAfterItStartedEvenIfTheSourceNoLongerListsIt() throws Exception {
        BookIndexer indexer = new BookIndexer(new FileSystemDocumentReader(), store);
        log.available(11);
        IngestionLogReader reader = new IngestionLogReader(tempDir.resolve("ingestion.db"));
        BookFiles alice = reader.find(11).orElseThrow();
        BookSource emptySource = new BookSource() {
            @Override
            public Optional<BookFiles> find(int bookId) {
                return Optional.empty();
            }

            @Override
            public List<BookFiles> listAvailable() throws StorageException {
                try {
                    // A newer update of book 11 completes after the rebuild has started.
                    indexer.index(alice);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return List.of();
            }
        };

        RebuildResult result = new IndexingService(emptySource, indexer, store, IndexListener.NONE).rebuild();

        assertEquals(0, result.booksRemoved());
        assertEquals(List.of(11), store.bookIds());
    }

    @Test
    void aSecondRebuildIsRejectedWhileOneIsRunning() throws Exception {
        CountDownLatch listing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BookSource slowSource = new BookSource() {
            @Override
            public Optional<BookFiles> find(int bookId) {
                return Optional.empty();
            }

            @Override
            public List<BookFiles> listAvailable() {
                listing.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return List.of();
            }
        };
        IndexingService slow = new IndexingService(slowSource, new BookIndexer(new FileSystemDocumentReader(), store), store, IndexListener.NONE);

        CompletableFuture<RebuildResult> first = CompletableFuture.supplyAsync(() -> {
            try {
                return slow.rebuild();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(listing.await(5, TimeUnit.SECONDS));

        assertThrows(RebuildInProgressException.class, slow::rebuild);

        release.countDown();
        assertNotNull(first.get(5, TimeUnit.SECONDS));
        assertNotNull(slow.rebuild());
    }

    @Test
    void statusReportsBooksLastUpdateAndSize() throws Exception {
        IndexStatus empty = service.status();
        assertEquals(0, empty.booksIndexed());
        assertNull(empty.lastUpdate());

        log.available(1342);
        service.update(1342);
        IndexStatus status = service.status();

        assertEquals(1, status.booksIndexed());
        assertNotNull(status.lastUpdate());
        assertTrue(status.sizeBytes() > 0);
    }

    @Test
    void theListenerIsNotifiedOnlyForCommittedBooks() throws Exception {
        List<Integer> notified = new CopyOnWriteArrayList<>();
        IndexingService listening = new IndexingService(new IngestionLogReader(tempDir.resolve("ingestion.db")),
                new BookIndexer(new FileSystemDocumentReader(), store), store, result -> notified.add(result.bookId()));
        log.available(1342).available(11).available(7, tempDir.resolve("7.header.txt"), tempDir.resolve("7.body.txt"));

        listening.update(1342);
        assertThrows(BookNotAvailableException.class, () -> listening.update(999));
        listening.rebuild();

        assertEquals(List.of(1342, 11, 1342), notified);
    }
}
