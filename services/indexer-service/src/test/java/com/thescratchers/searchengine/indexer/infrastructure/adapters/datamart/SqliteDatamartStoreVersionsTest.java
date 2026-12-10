package com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart;

import com.thescratchers.searchengine.common.infrastructure.Sqlite;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Design A versions of the datamart (documents/cluster.md, section 9.1). */
class SqliteDatamartStoreVersionsTest {

    private static final BookRecord PRIDE = new BookRecord(1342, "Pride and Prejudice", "Jane Austen", "en", 1998);
    private static final BookRecord ALICE = new BookRecord(11, "Alice", "Lewis Carroll", "en", 2008);

    @TempDir
    Path tempDir;

    @Test
    void theOriginIsTheWorkerIdPlusAUuidAndSurvivesReopening() throws Exception {
        Path db = tempDir.resolve("datamart.db");

        String origin = new SqliteDatamartStore(db, "n1-w1").origin();

        assertTrue(origin.matches("n1-w1:[0-9a-f-]{36}"), origin);
        assertEquals(origin, new SqliteDatamartStore(db, "n9-w9").origin());
        assertEquals(Map.of(origin, 0L), feed(db).versions());
    }

    @Test
    void aNewDatabaseIsANewOrigin() throws Exception {
        String first = new SqliteDatamartStore(tempDir.resolve("a.db"), "n1-w1").origin();
        String second = new SqliteDatamartStore(tempDir.resolve("b.db"), "n1-w1").origin();

        assertNotEquals(first, second);
    }

    @Test
    void everyCommittedBookGetsTheNextVersion() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(db, "n1-w1");

        store.indexBook(PRIDE, Map.of("pride", 50, "prejudice", 8));
        store.indexBook(ALICE, Map.of("alice", 3));

        ChangePage page = feed(db).changesAfter(store.origin(), 0, 10).orElseThrow();
        assertEquals(2, page.upTo());
        assertEquals(List.of(1L, 2L), versions(page));
        IndexChange pride = page.changes().get(0);
        assertEquals(ChangeType.UPSERT, pride.type());
        assertEquals(PRIDE, pride.book());
        assertEquals(Map.of("pride", 50, "prejudice", 8), pride.postings());
        assertEquals(Instant.parse(pride.indexedAt()), Instant.parse(indexedAt(db, 1342)));
    }

    @Test
    void reindexingABookKeepsOnlyItsLatestChange() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(db, "n1-w1");

        store.indexBook(PRIDE, Map.of("old", 1));
        store.indexBook(ALICE, Map.of("alice", 3));
        store.indexBook(PRIDE, Map.of("new", 2));

        ChangePage page = feed(db).changesAfter(store.origin(), 0, 10).orElseThrow();
        assertEquals(List.of(2L, 3L), versions(page));
        assertEquals(Map.of("new", 2), page.changes().get(1).postings());
    }

    @Test
    void aRemovalLeavesATombstoneWithTheNextVersion() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(db, "n1-w1");
        store.indexBook(PRIDE, Map.of("pride", 50));

        assertTrue(store.deleteBookIndexedBefore(1342, Instant.now().plusSeconds(60)));

        ChangePage page = feed(db).changesAfter(store.origin(), 0, 10).orElseThrow();
        assertEquals(2, page.upTo());
        IndexChange tombstone = page.changes().get(0);
        assertEquals(ChangeType.DELETE, tombstone.type());
        assertEquals(2, tombstone.indexVersion());
        assertEquals(1342, tombstone.book().bookId());
    }

    @Test
    void aRemovalThatRemovesNothingIsNotAChange() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        SqliteDatamartStore store = new SqliteDatamartStore(db, "n1-w1");
        store.indexBook(PRIDE, Map.of("pride", 50));

        assertFalse(store.deleteBookIndexedBefore(1342, Instant.EPOCH));
        assertFalse(store.deleteBookIndexedBefore(99, Instant.now().plusSeconds(60)));

        assertEquals(Map.of(store.origin(), 1L), feed(db).versions());
    }

    @Test
    void concurrentWritersNeverShareAVersion() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        // Two instances on one file behave like two processes; two threads each add a second writer.
        SqliteDatamartStore first = new SqliteDatamartStore(db, "n1-w1");
        SqliteDatamartStore second = new SqliteDatamartStore(db, "n1-w1");
        int booksPerWriter = 25;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int w = 0; w < 4; w++) {
                SqliteDatamartStore store = w % 2 == 0 ? first : second;
                int base = w * 1000;
                writers.add(pool.submit(() -> {
                    for (int i = 1; i <= booksPerWriter; i++) {
                        store.indexBook(new BookRecord(base + i, "Book " + (base + i), null, null, null),
                                Map.of("term", i));
                    }
                    return null;
                }));
            }
            for (Future<?> writer : writers) {
                writer.get();
            }
        } finally {
            pool.shutdownNow();
        }

        int total = 4 * booksPerWriter;
        ChangePage page = feed(db).changesAfter(first.origin(), 0, total).orElseThrow();
        assertEquals(LongStream.rangeClosed(1, total).boxed().toList(), versions(page));
        assertEquals(total, page.upTo());
    }

    @Test
    void booksOfAStage2DatamartGetVersionsWhenItIsOpened() throws Exception {
        Path db = tempDir.resolve("datamart.db");
        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE books (book_id INTEGER PRIMARY KEY, title TEXT NOT NULL, author TEXT, "
                    + "language TEXT, year INTEGER, indexed_at TEXT NOT NULL)");
            stmt.execute("CREATE TABLE postings (term TEXT NOT NULL, book_id INTEGER NOT NULL, "
                    + "frequency INTEGER NOT NULL, PRIMARY KEY (term, book_id))");
            stmt.execute("INSERT INTO books VALUES (84, 'Frankenstein', NULL, 'en', NULL, '2026-11-01T10:00:00Z'), "
                    + "(11, 'Alice', NULL, 'en', NULL, '2026-11-01T09:00:00Z')");
            stmt.execute("INSERT INTO postings VALUES ('monster', 84, 30), ('alice', 11, 3)");
        }

        SqliteDatamartStore store = new SqliteDatamartStore(db, "n1-w1");
        store.indexBook(PRIDE, Map.of("pride", 50));
        new SqliteDatamartStore(db, "n1-w1"); // reopening backfills nothing twice

        ChangePage page = feed(db).changesAfter(store.origin(), 0, 10).orElseThrow();
        assertEquals(List.of(1L, 2L, 3L), versions(page));
        assertEquals(List.of(11, 84, 1342), page.changes().stream().map(c -> c.book().bookId()).toList());
        assertEquals("2026-11-01T09:00:00Z", page.changes().get(0).indexedAt());
        assertEquals(Map.of("monster", 30), page.changes().get(1).postings());
    }

    private static SqliteIndexChanges feed(Path db) {
        return new SqliteIndexChanges(db);
    }

    private static List<Long> versions(ChangePage page) {
        return page.changes().stream().map(IndexChange::indexVersion).toList();
    }

    private static String indexedAt(Path db, int bookId) throws Exception {
        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT indexed_at FROM books WHERE book_id = " + bookId)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
