package com.thescratchers.searchengine.common.infrastructure;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteIndexChangesTest {

    private static final String ORIGIN = "n1-w1:aaaa";
    private static final String OTHER = "n2-w1:bbbb";

    @TempDir
    Path tempDir;

    private Path db;
    private SqliteIndexChanges feed;

    @BeforeEach
    void createDatabase() throws SQLException {
        db = tempDir.resolve("datamart.db");
        feed = new SqliteIndexChanges(db);
        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE books (book_id INTEGER PRIMARY KEY, title TEXT NOT NULL, author TEXT, "
                    + "language TEXT, year INTEGER, indexed_at TEXT NOT NULL)");
            stmt.execute("CREATE TABLE postings (term TEXT NOT NULL, book_id INTEGER NOT NULL, "
                    + "frequency INTEGER NOT NULL, PRIMARY KEY (term, book_id))");
            SqliteIndexChanges.createSchema(conn);
            SqliteIndexChanges.createSchema(conn); // idempotent
        }
    }

    @Test
    void versionsAreEmptyBeforeAnyChange() throws Exception {
        assertEquals(Map.of(), feed.versions());
        assertEquals(Optional.empty(), feed.changesAfter(ORIGIN, 0, 10));
    }

    @Test
    void reportsTheVersionOfEveryOrigin() throws Exception {
        upsert(ORIGIN, 1, new BookRecord(11, "A", null, "en", null), Map.of("a", 1));
        upsert(OTHER, 7, new BookRecord(12, "B", null, "en", null), Map.of("b", 1));

        assertEquals(Map.of(ORIGIN, 1L, OTHER, 7L), feed.versions());
    }

    @Test
    void returnsTheChangesOfOneOriginInVersionOrderWithBookAndPostings() throws Exception {
        BookRecord pride = new BookRecord(1342, "Pride and Prejudice", "Jane Austen", "en", 1998);
        upsert(ORIGIN, 2, pride, Map.of("pride", 50, "prejudice", 8));
        upsert(ORIGIN, 1, new BookRecord(84, "Frankenstein", "Mary Shelley", "en", null), Map.of("monster", 30));
        upsert(OTHER, 1, new BookRecord(11, "Alice", null, null, null), Map.of("alice", 3));

        ChangePage page = feed.changesAfter(ORIGIN, 0, 10).orElseThrow();

        assertEquals(ORIGIN, page.origin());
        assertEquals(2, page.upTo());
        assertEquals(List.of(1L, 2L), page.changes().stream().map(IndexChange::indexVersion).toList());
        IndexChange second = page.changes().get(1);
        assertEquals(ChangeType.UPSERT, second.type());
        assertEquals(pride, second.book());
        assertEquals(Map.of("pride", 50, "prejudice", 8), second.postings());
        assertEquals("2026-12-15T17:30:02Z", second.indexedAt());
    }

    @Test
    void returnsOnlyChangesAfterTheGivenVersion() throws Exception {
        upsert(ORIGIN, 1, new BookRecord(1, "One", null, null, null), Map.of("one", 1));
        upsert(ORIGIN, 2, new BookRecord(2, "Two", null, null, null), Map.of("two", 1));

        ChangePage page = feed.changesAfter(ORIGIN, 1, 10).orElseThrow();

        assertEquals(List.of(2L), page.changes().stream().map(IndexChange::indexVersion).toList());
        assertEquals(2, page.upTo());
    }

    @Test
    void aFullPageEndsAtItsLastChangeSoThePullerAsksAgain() throws Exception {
        for (int v = 1; v <= 3; v++) {
            upsert(ORIGIN, v, new BookRecord(v, "Book " + v, null, null, null), Map.of("t", v));
        }

        ChangePage first = feed.changesAfter(ORIGIN, 0, 2).orElseThrow();
        ChangePage second = feed.changesAfter(ORIGIN, first.upTo(), 2).orElseThrow();

        assertEquals(2, first.upTo());
        assertEquals(List.of(3L), second.changes().stream().map(IndexChange::indexVersion).toList());
        assertEquals(3, second.upTo());
    }

    @Test
    void upToCoversVersionsWithNoChangeLeft() throws Exception {
        // Book 5 was indexed as version 1 and again as version 3: only version 3 is kept.
        upsert(ORIGIN, 1, new BookRecord(5, "Old", null, null, null), Map.of("old", 1));
        upsert(ORIGIN, 2, new BookRecord(6, "Six", null, null, null), Map.of("six", 1));
        upsert(ORIGIN, 3, new BookRecord(5, "New", null, null, null), Map.of("new", 1));
        advance(ORIGIN, 4); // version 4 lost a conflict on a copy: no change, but it is covered

        ChangePage page = feed.changesAfter(ORIGIN, 0, 10).orElseThrow();

        assertEquals(List.of(2L, 3L), page.changes().stream().map(IndexChange::indexVersion).toList());
        assertEquals(4, page.upTo());
        assertEquals(Map.of("new", 1), page.changes().get(1).postings());
    }

    @Test
    void aRemovalIsATombstoneWithOnlyTheBookId() throws Exception {
        try (Connection conn = Sqlite.open(db)) {
            SqliteIndexChanges.putChange(conn, ORIGIN, 1, ChangeType.DELETE, 1342, "2026-12-15T18:00:00Z");
            SqliteIndexChanges.advanceOrigin(conn, ORIGIN, 1);
        }

        IndexChange change = feed.changesAfter(ORIGIN, 0, 10).orElseThrow().changes().get(0);

        assertEquals(IndexChange.delete(1, "2026-12-15T18:00:00Z", 1342), change);
        assertNull(change.postings());
    }

    @Test
    void anOriginNeverMovesBackwards() throws Exception {
        advance(ORIGIN, 5);
        advance(ORIGIN, 3);

        assertEquals(Map.of(ORIGIN, 5L), feed.versions());
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> feed.changesAfter(ORIGIN, -1, 10));
        assertThrows(IllegalArgumentException.class, () -> feed.changesAfter(ORIGIN, 0, 0));
    }

    @Test
    void anUpsertWhoseBookIsMissingIsReportedAsAStorageError() throws Exception {
        try (Connection conn = Sqlite.open(db)) {
            SqliteIndexChanges.putChange(conn, ORIGIN, 1, ChangeType.UPSERT, 99, "2026-12-15T18:00:00Z");
            SqliteIndexChanges.advanceOrigin(conn, ORIGIN, 1);
        }

        StorageException error = assertThrows(StorageException.class,
                () -> feed.changesAfter(ORIGIN, 0, 10));
        assertTrue(error.getCause().getMessage().contains("book 99"));
    }

    /** Writes a book, its postings and its change in one transaction, as the stores do. */
    private void upsert(String origin, long version, BookRecord book, Map<String, Integer> postings)
            throws SQLException {
        try (Connection conn = Sqlite.open(db)) {
            conn.setAutoCommit(false);
            try (PreparedStatement delete = conn.prepareStatement("DELETE FROM postings WHERE book_id = ?")) {
                delete.setInt(1, book.bookId());
                delete.executeUpdate();
            }
            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO postings(term, book_id, frequency) VALUES (?, ?, ?)")) {
                for (Map.Entry<String, Integer> entry : postings.entrySet()) {
                    insert.setString(1, entry.getKey());
                    insert.setInt(2, book.bookId());
                    insert.setInt(3, entry.getValue());
                    insert.executeUpdate();
                }
            }
            try (PreparedStatement upsert = conn.prepareStatement("INSERT OR REPLACE INTO books"
                    + "(book_id, title, author, language, year, indexed_at) VALUES (?, ?, ?, ?, ?, ?)")) {
                upsert.setInt(1, book.bookId());
                upsert.setString(2, book.title());
                upsert.setString(3, book.author());
                upsert.setString(4, book.language());
                upsert.setObject(5, book.year());
                upsert.setString(6, indexedAt(version));
                upsert.executeUpdate();
            }
            SqliteIndexChanges.putChange(conn, origin, version, ChangeType.UPSERT, book.bookId(), indexedAt(version));
            SqliteIndexChanges.advanceOrigin(conn, origin, version);
            conn.commit();
        }
    }

    private void advance(String origin, long version) throws SQLException {
        try (Connection conn = Sqlite.open(db)) {
            SqliteIndexChanges.advanceOrigin(conn, origin, version);
        }
    }

    private static String indexedAt(long version) {
        return "2026-12-15T17:30:0" + version + "Z";
    }
}
