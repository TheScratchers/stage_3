package com.thescratchers.searchengine.search.infrastructure.adapters.datamart;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Sqlite;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import com.thescratchers.searchengine.search.architecture.domain.ChangeOrder;
import com.thescratchers.searchengine.search.architecture.domain.ChangeOrder.Stamp;
import com.thescratchers.searchengine.search.architecture.ports.IndexCopy;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Map;

/**
 * {@link IndexCopy} adapter over {@code DATA_DIR/datamarts/search-copy.db} (documents/cluster.md,
 * section 9.1).
 *
 * <p>The copy has the contract schema of the datamart ({@code books}, {@code postings},
 * {@code index_meta}; {@code documents/contracts.md}), so {@link SqliteDatamartReader} reads it
 * unchanged, plus the change feed of {@link SqliteIndexChanges}, which records the winning change of
 * every book and the version applied for every origin. A copy serves that feed to its peers through
 * the same routes as an indexer.
 *
 * <p>{@code index_meta.last_update} is the latest {@code indexed_at} the copy has stored, not the
 * time it applied it, so two copies that hold the same changes are identical.
 *
 * <p>The copy expects one writer (the replicator); {@link #apply} is synchronized so that a second
 * thread in the same process waits instead of failing on SQLite's write lock.
 */
public final class SqliteIndexCopy implements IndexCopy {

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS books ("
                + "book_id INTEGER PRIMARY KEY, "
                + "title TEXT NOT NULL, "
                + "author TEXT, "
                + "language TEXT, "
                + "year INTEGER, "
                + "indexed_at TEXT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS postings ("
                + "term TEXT NOT NULL, "
                + "book_id INTEGER NOT NULL, "
                + "frequency INTEGER NOT NULL, "
                + "PRIMARY KEY (term, book_id))",
        "CREATE INDEX IF NOT EXISTS idx_postings_book ON postings(book_id)",
        "CREATE TABLE IF NOT EXISTS index_meta (key TEXT PRIMARY KEY, value TEXT)"
    };

    private static final String SELECT_STAMP =
            "SELECT origin, version, indexed_at FROM index_changes WHERE book_id = ?";
    private static final String DELETE_BOOK = "DELETE FROM books WHERE book_id = ?";
    private static final String DELETE_POSTINGS = "DELETE FROM postings WHERE book_id = ?";
    private static final String INSERT_POSTING =
            "INSERT INTO postings(term, book_id, frequency) VALUES (?, ?, ?)";
    private static final String UPSERT_BOOK =
            "INSERT OR REPLACE INTO books(book_id, title, author, language, year, indexed_at) "
            + "VALUES (?, ?, ?, ?, ?, ?)";
    /** Keeps the latest time, compared as instants because {@code Instant.toString()} varies in length. */
    private static final String ADVANCE_LAST_UPDATE =
            "INSERT INTO index_meta(key, value) VALUES ('last_update', ?) "
            + "ON CONFLICT(key) DO UPDATE SET value = excluded.value "
            + "WHERE value IS NULL OR unixepoch(excluded.value, 'subsec') > unixepoch(value, 'subsec')";

    private final Path dbFile;
    private final SqliteIndexChanges feed;

    /**
     * Opens the copy at {@code dbFile}, creating its parent directories, the file and the schema if
     * they do not exist yet. An existing copy keeps its data, so a restarted search instance only
     * pulls what it missed.
     *
     * @throws StorageException if the database cannot be opened or the schema cannot be created
     */
    public SqliteIndexCopy(Path dbFile) throws StorageException {
        this.dbFile = dbFile;
        this.feed = new SqliteIndexChanges(dbFile);
        transaction("create the index copy schema", conn -> {
            try (Statement stmt = conn.createStatement()) {
                for (String ddl : SCHEMA) {
                    stmt.execute(ddl);
                }
            }
            SqliteIndexChanges.createSchema(conn);
            return null;
        });
    }

    /** The change feed of the copy, served to its peers through {@code IndexSyncRoutes}. */
    public SqliteIndexChanges feed() {
        return feed;
    }

    @Override
    public Map<String, Long> versions() throws StorageException {
        return feed.versions();
    }

    @Override
    public synchronized int apply(ChangePage page) throws StorageException {
        String origin = page.origin();
        for (IndexChange change : page.changes()) {
            validate(origin, change);
        }
        return transaction("apply changes of " + origin, conn -> {
            long held = SqliteIndexChanges.version(conn, origin).orElse(0L);
            long reached = page.upTo();
            int stored = 0;
            for (IndexChange change : page.changes()) {
                reached = Math.max(reached, change.indexVersion());
                if (change.indexVersion() <= held) {
                    continue;
                }
                Stamp candidate = Stamp.of(origin, change.indexVersion(), change.indexedAt());
                if (ChangeOrder.replaces(candidate, currentStamp(conn, change.book().bookId()))) {
                    store(conn, origin, change);
                    stored++;
                }
            }
            SqliteIndexChanges.advanceOrigin(conn, origin, reached);
            return stored;
        });
    }

    /** Rejects a change before the transaction starts, so a bad page applies nothing. */
    private static void validate(String origin, IndexChange change) {
        Stamp.of(origin, change.indexVersion(), change.indexedAt());
        if (change.indexVersion() < 1) {
            throw new IllegalArgumentException("index_version must be 1 or greater but was " + change.indexVersion());
        }
        if (change.type() == ChangeType.UPSERT && (change.postings() == null || change.book().title() == null)) {
            throw new IllegalArgumentException("Upsert " + change.indexVersion() + " of book "
                    + change.book().bookId() + " has no title or no postings");
        }
    }

    private static Stamp currentStamp(Connection conn, int bookId) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(SELECT_STAMP)) {
            stmt.setInt(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Stamp.of(rs.getString(1), rs.getLong(2), rs.getString(3)) : null;
            }
        }
    }

    /** Replaces whatever the copy holds for the book with {@code change}. */
    private static void store(Connection conn, String origin, IndexChange change) throws SQLException {
        BookRecord book = change.book();
        execute(conn, DELETE_POSTINGS, book.bookId());
        if (change.type() == ChangeType.DELETE) {
            execute(conn, DELETE_BOOK, book.bookId());
        } else {
            insertPostings(conn, book.bookId(), change.postings());
            upsertBook(conn, book, change.indexedAt());
        }
        SqliteIndexChanges.putChange(conn, origin, change.indexVersion(), change.type(), book.bookId(),
                change.indexedAt());
        try (PreparedStatement stmt = conn.prepareStatement(ADVANCE_LAST_UPDATE)) {
            stmt.setString(1, change.indexedAt());
            stmt.executeUpdate();
        }
    }

    private static void insertPostings(Connection conn, int bookId, Map<String, Integer> postings)
            throws SQLException {
        try (PreparedStatement insert = conn.prepareStatement(INSERT_POSTING)) {
            for (Map.Entry<String, Integer> entry : postings.entrySet()) {
                insert.setString(1, entry.getKey());
                insert.setInt(2, bookId);
                insert.setInt(3, entry.getValue());
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    private static void upsertBook(Connection conn, BookRecord book, String indexedAt) throws SQLException {
        try (PreparedStatement upsert = conn.prepareStatement(UPSERT_BOOK)) {
            upsert.setInt(1, book.bookId());
            upsert.setString(2, book.title());
            upsert.setString(3, book.author());
            upsert.setString(4, book.language());
            if (book.year() == null) {
                upsert.setNull(5, Types.INTEGER);
            } else {
                upsert.setInt(5, book.year());
            }
            upsert.setString(6, indexedAt);
            upsert.executeUpdate();
        }
    }

    private static void execute(Connection conn, String sql, int bookId) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, bookId);
            stmt.executeUpdate();
        }
    }

    /** Runs {@code work} in one transaction: committed if it returns, rolled back if it throws. */
    private <T> T transaction(String action, SqlWork<T> work) throws StorageException {
        try (Connection conn = Sqlite.open(dbFile)) {
            conn.setAutoCommit(false);
            T result;
            try {
                result = work.run(conn);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
            conn.setAutoCommit(true);
            Sqlite.checkpoint(conn);
            return result;
        } catch (SQLException e) {
            throw new StorageException("Cannot " + action + " in " + dbFile, e);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }
}
