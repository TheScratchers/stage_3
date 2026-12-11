package com.thescratchers.searchengine.indexer.infrastructure.adapters.datamart;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Sqlite;
import com.thescratchers.searchengine.common.infrastructure.SqliteIndexChanges;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.indexer.architecture.model.IndexVersion;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * {@link IndexStore} adapter over the SQLite datamart ({@code datamart.db}): book metadata, the
 * inverted index with term frequencies, and index metadata. The schema is the team contract read by
 * the Search Service ({@code documents/contracts.md}).
 *
 * <p>Every method opens and closes its own connection through {@link Sqlite#open}, so an instance
 * holds no connection and can be shared by several threads; SQLite serialises the writers. Every
 * {@link SQLException} is reported as a {@link StorageException}, the exception of the port.
 *
 * <p>Design A (documents/cluster.md, section 9.1): the datamart is one <em>index origin</em>,
 * {@code <WORKER_ID>:<uuid>}, created with the database and kept in {@code index_meta}. Every
 * committed change (an indexed book, or a removal, which leaves a tombstone) gets the next
 * {@code index_version} of the origin inside its own transaction, through the change feed of
 * {@link SqliteIndexChanges}, so version order is commit order.
 */
public final class SqliteDatamartStore implements IndexStore {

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

    private static final String DELETE_POSTINGS = "DELETE FROM postings WHERE book_id = ?";
    private static final String INSERT_POSTING =
            "INSERT INTO postings(term, book_id, frequency) VALUES (?, ?, ?)";
    private static final String UPSERT_BOOK =
            "INSERT OR REPLACE INTO books(book_id, title, author, language, year, indexed_at) "
            + "VALUES (?, ?, ?, ?, ?, ?)";
    private static final String UPSERT_LAST_UPDATE =
            "INSERT OR REPLACE INTO index_meta(key, value) VALUES ('last_update', ?)";
    private static final String SELECT_BOOK =
            "SELECT book_id, title, author, language, year FROM books WHERE book_id = ?";
    private static final String SELECT_BOOKS_FOR_TERM =
            "SELECT book_id FROM postings WHERE term = ? ORDER BY book_id";
    private static final String COUNT_BOOKS = "SELECT COUNT(*) FROM books";
    private static final String COUNT_POSTINGS = "SELECT COUNT(*) FROM postings WHERE book_id = ?";
    private static final String SELECT_BOOK_IDS = "SELECT book_id FROM books ORDER BY book_id";
    /**
     * Deletes the book row only if it was indexed strictly before the cutoff. Both sides are
     * compared as instants (milliseconds), not as strings, because {@link Instant#toString()} omits
     * trailing zero fractions and would not sort lexicographically.
     */
    private static final String DELETE_BOOK_INDEXED_BEFORE = "DELETE FROM books WHERE book_id = ? "
            + "AND unixepoch(indexed_at, 'subsec') < unixepoch(?, 'subsec')";
    private static final String SELECT_LAST_UPDATE = "SELECT value FROM index_meta WHERE key = 'last_update'";
    private static final String INSERT_ORIGIN_IF_MISSING =
            "INSERT OR IGNORE INTO index_meta(key, value) VALUES ('index_origin', ?)";
    private static final String SELECT_ORIGIN = "SELECT value FROM index_meta WHERE key = 'index_origin'";
    /** Gives a version to every book that has none, in book id order (a datamart from Stage 2). */
    private static final String BACKFILL_CHANGES =
            "INSERT INTO index_changes(book_id, origin, version, type, indexed_at) "
            + "SELECT book_id, ?, ? + ROW_NUMBER() OVER (ORDER BY book_id), 'upsert', indexed_at FROM books "
            + "WHERE book_id NOT IN (SELECT book_id FROM index_changes)";
    private static final String WAL_SUFFIX = "-wal";

    /** Worker id of the origin when none is given (tests, benchmarks, a single machine). */
    public static final String DEFAULT_WORKER_ID = "local";

    private final Path dbFile;
    private final String origin;

    /** Same as {@link #SqliteDatamartStore(Path, String)} with {@link #DEFAULT_WORKER_ID}. */
    public SqliteDatamartStore(Path dbFile) throws StorageException {
        this(dbFile, DEFAULT_WORKER_ID);
    }

    /**
     * Opens the datamart at {@code dbFile}, creating its parent directories, the file, the schema
     * and the index origin {@code <workerId>:<uuid>} if they do not exist yet. An existing origin is
     * kept, whatever {@code workerId} is now, so its versions are never reused.
     *
     * @throws StorageException if the database cannot be opened or the schema cannot be created
     */
    public SqliteDatamartStore(Path dbFile, String workerId) throws StorageException {
        this.dbFile = dbFile;
        read("create the datamart schema", conn -> {
            try (Statement stmt = conn.createStatement()) {
                for (String ddl : SCHEMA) {
                    stmt.execute(ddl);
                }
            }
            SqliteIndexChanges.createSchema(conn);
            return null;
        });
        this.origin = transaction("create the index origin", conn -> {
            // A write first: it takes the write lock, so two processes opening a new file agree on one origin.
            try (PreparedStatement insert = conn.prepareStatement(INSERT_ORIGIN_IF_MISSING)) {
                insert.setString(1, workerId + ":" + UUID.randomUUID());
                insert.executeUpdate();
            }
            String stored;
            try (PreparedStatement select = conn.prepareStatement(SELECT_ORIGIN);
                 ResultSet rs = select.executeQuery()) {
                rs.next();
                stored = rs.getString(1);
            }
            long version = SqliteIndexChanges.version(conn, stored).orElse(0L);
            int backfilled;
            try (PreparedStatement backfill = conn.prepareStatement(BACKFILL_CHANGES)) {
                backfill.setString(1, stored);
                backfill.setLong(2, version);
                backfilled = backfill.executeUpdate();
            }
            SqliteIndexChanges.advanceOrigin(conn, stored, version + backfilled);
            return stored;
        });
    }

    /** The index origin of this datamart, {@code <WORKER_ID>:<uuid>}. */
    public String origin() {
        return origin;
    }

    /**
     * Stores a book and its postings in a single transaction, replacing any previous version of the
     * book: its old postings are deleted, the new ones inserted, the {@code books} row upserted and
     * {@code index_meta.last_update} updated, and the change gets the next version of the origin.
     * Either all of it is committed or nothing is, so re-indexing a book never duplicates rows and a
     * failure never leaves it half indexed.
     */
    @Override
    public Optional<IndexVersion> indexBook(BookRecord book, Map<String, Integer> termFrequencies)
            throws StorageException {
        String now = Instant.now().toString();
        long version = transaction("index book " + book.bookId(), conn -> {
            try (PreparedStatement delete = conn.prepareStatement(DELETE_POSTINGS)) {
                delete.setInt(1, book.bookId());
                delete.executeUpdate();
            }
            try (PreparedStatement insert = conn.prepareStatement(INSERT_POSTING)) {
                for (Map.Entry<String, Integer> entry : termFrequencies.entrySet()) {
                    insert.setString(1, entry.getKey());
                    insert.setInt(2, book.bookId());
                    insert.setInt(3, entry.getValue());
                    insert.addBatch();
                }
                insert.executeBatch();
            }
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
                upsert.setString(6, now);
                upsert.executeUpdate();
            }
            updateLastUpdate(conn, now);
            return recordChange(conn, ChangeType.UPSERT, book.bookId(), now);
        });
        return Optional.of(new IndexVersion(origin, version));
    }

    /**
     * Removes a book and its postings in a single transaction, but only if the book was last indexed
     * strictly before {@code cutoff}; when it is removed, {@code index_meta.last_update} is updated and
     * a tombstone gets the next version of the origin.
     *
     * <p>The condition is checked by the same statement that takes SQLite's write lock, so a
     * concurrent {@link #indexBook} either commits before it (and its newer {@code indexed_at} keeps
     * the book) or after it (and simply indexes the book again). A rebuild uses its start time as the
     * cutoff, so it can never remove an update that was completed while it was running.
     */
    @Override
    public boolean deleteBookIndexedBefore(int bookId, Instant cutoff) throws StorageException {
        return transaction("remove book " + bookId, conn -> {
            int removed;
            try (PreparedStatement delete = conn.prepareStatement(DELETE_BOOK_INDEXED_BEFORE)) {
                delete.setInt(1, bookId);
                delete.setString(2, cutoff.toString());
                removed = delete.executeUpdate();
            }
            if (removed > 0) {
                try (PreparedStatement delete = conn.prepareStatement(DELETE_POSTINGS)) {
                    delete.setInt(1, bookId);
                    delete.executeUpdate();
                }
                String now = Instant.now().toString();
                updateLastUpdate(conn, now);
                recordChange(conn, ChangeType.DELETE, bookId, now);
            }
            return removed > 0;
        });
    }

    @Override
    public int countBooks() throws StorageException {
        return read("count the indexed books", conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(COUNT_BOOKS);
                 ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        });
    }

    @Override
    public List<Integer> bookIds() throws StorageException {
        return read("list the indexed books", conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_BOOK_IDS)) {
                return ids(stmt);
            }
        });
    }

    @Override
    public Optional<String> lastUpdate() throws StorageException {
        return read("read the last update", conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_LAST_UPDATE);
                 ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        });
    }

    /**
     * Returns the bytes the datamart occupies on disk: the database file plus its write-ahead log,
     * which holds committed pages until SQLite checkpoints them into the database file.
     */
    @Override
    public long sizeBytes() throws StorageException {
        Path wal = dbFile.resolveSibling(dbFile.getFileName() + WAL_SUFFIX);
        long size = 0;
        try {
            for (Path file : List.of(dbFile, wal)) {
                if (Files.exists(file)) {
                    size += Files.size(file);
                }
            }
        } catch (IOException e) {
            throw new StorageException("Cannot read the size of " + dbFile, e);
        }
        return size;
    }

    /** Returns the metadata of a book, or empty if it has not been indexed. Used by tests and benchmarks. */
    public Optional<BookRecord> findBook(int bookId) throws StorageException {
        return read("read book " + bookId, conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_BOOK)) {
                stmt.setInt(1, bookId);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    int year = rs.getInt("year");
                    Integer nullableYear = rs.wasNull() ? null : year;
                    return Optional.of(new BookRecord(rs.getInt("book_id"), rs.getString("title"),
                            rs.getString("author"), rs.getString("language"), nullableYear));
                }
            }
        });
    }

    /** Returns the ids of the books containing {@code term}, ordered by book id. Used by tests. */
    public List<Integer> booksForTerm(String term) throws StorageException {
        return read("look up term " + term, conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_BOOKS_FOR_TERM)) {
                stmt.setString(1, term);
                return ids(stmt);
            }
        });
    }

    /** Returns the number of postings (distinct terms) stored for a book. Used by tests and benchmarks. */
    public int countPostings(int bookId) throws StorageException {
        return read("count the postings of book " + bookId, conn -> {
            try (PreparedStatement stmt = conn.prepareStatement(COUNT_POSTINGS)) {
                stmt.setInt(1, bookId);
                try (ResultSet rs = stmt.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    private static List<Integer> ids(PreparedStatement stmt) throws SQLException {
        List<Integer> ids = new ArrayList<>();
        try (ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                ids.add(rs.getInt(1));
            }
        }
        return ids;
    }

    /**
     * Gives the change the next version of the origin. It runs inside a write transaction whose first
     * statement already took SQLite's write lock, so no other writer can take the same version.
     */
    private long recordChange(Connection conn, ChangeType type, int bookId, String indexedAt) throws SQLException {
        long version = SqliteIndexChanges.version(conn, origin).orElse(0L) + 1;
        SqliteIndexChanges.putChange(conn, origin, version, type, bookId, indexedAt);
        SqliteIndexChanges.advanceOrigin(conn, origin, version);
        return version;
    }

    private static void updateLastUpdate(Connection conn, String instant) throws SQLException {
        try (PreparedStatement meta = conn.prepareStatement(UPSERT_LAST_UPDATE)) {
            meta.setString(1, instant);
            meta.executeUpdate();
        }
    }

    /** Runs {@code work} on a new connection in auto-commit mode. */
    private <T> T read(String action, SqlWork<T> work) throws StorageException {
        try (Connection conn = Sqlite.open(dbFile)) {
            return work.run(conn);
        } catch (SQLException e) {
            throw new StorageException("Cannot " + action + " in " + dbFile, e);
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
