package com.thescratchers.searchengine.common.infrastructure;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The change feed of a Design A index database (documents/cluster.md, section 9.1), shared by the
 * indexer's {@code datamart.db} and the search copies' {@code search-copy.db}.
 *
 * <p>It adds two tables next to the contract tables {@code books} and {@code postings}, which the
 * database must already have:
 * <ul>
 *   <li>{@code index_origins(origin, version)}: the version held for each origin. An indexer has one
 *       row, its own origin; a copy has one per origin it has pulled.</li>
 *   <li>{@code index_changes(book_id, origin, version, type, indexed_at)}: the latest (winning)
 *       change of each book. No history is kept: the metadata and postings of an upsert are those of
 *       {@code books} and {@code postings}, and a delete is a tombstone.</li>
 * </ul>
 *
 * <p>The static methods write inside the caller's transaction, so a change and its version commit
 * together with the book. The instance methods read in their own transaction, on one snapshot.
 */
public final class SqliteIndexChanges {

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS index_origins ("
                + "origin TEXT PRIMARY KEY, "
                + "version INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS index_changes ("
                + "book_id INTEGER PRIMARY KEY, "
                + "origin TEXT NOT NULL, "
                + "version INTEGER NOT NULL, "
                + "type TEXT NOT NULL, "
                + "indexed_at TEXT NOT NULL)",
        "CREATE INDEX IF NOT EXISTS idx_index_changes_origin ON index_changes(origin, version)"
    };

    private static final String SELECT_VERSIONS = "SELECT origin, version FROM index_origins ORDER BY origin";
    private static final String SELECT_VERSION = "SELECT version FROM index_origins WHERE origin = ?";
    private static final String SELECT_CHANGES =
            "SELECT c.book_id, c.version, c.type, c.indexed_at, b.title, b.author, b.language, b.year "
            + "FROM index_changes c LEFT JOIN books b ON b.book_id = c.book_id "
            + "WHERE c.origin = ? AND c.version > ? ORDER BY c.version LIMIT ?";
    private static final String SELECT_POSTINGS = "SELECT term, frequency FROM postings WHERE book_id = ? ORDER BY term";
    private static final String UPSERT_CHANGE =
            "INSERT OR REPLACE INTO index_changes(book_id, origin, version, type, indexed_at) VALUES (?, ?, ?, ?, ?)";
    private static final String ADVANCE_ORIGIN =
            "INSERT INTO index_origins(origin, version) VALUES (?, ?) "
            + "ON CONFLICT(origin) DO UPDATE SET version = MAX(version, excluded.version)";

    private final Path dbFile;

    /** Reads the change feed of the database at {@code dbFile}, whose schema already exists. */
    public SqliteIndexChanges(Path dbFile) {
        this.dbFile = dbFile;
    }

    /** Creates the two feed tables if they do not exist yet. */
    public static void createSchema(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            for (String ddl : SCHEMA) {
                stmt.execute(ddl);
            }
        }
    }

    /**
     * Records the latest change of {@code bookId}, replacing the previous one. The caller writes the
     * book itself ({@code books}, {@code postings}) in the same transaction.
     */
    public static void putChange(Connection conn, String origin, long version, ChangeType type, int bookId,
                                 String indexedAt) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(UPSERT_CHANGE)) {
            stmt.setInt(1, bookId);
            stmt.setString(2, origin);
            stmt.setLong(3, version);
            stmt.setString(4, type.wireName());
            stmt.setString(5, indexedAt);
            stmt.executeUpdate();
        }
    }

    /** Moves the version held for {@code origin} to {@code version}, never backwards. */
    public static void advanceOrigin(Connection conn, String origin, long version) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(ADVANCE_ORIGIN)) {
            stmt.setString(1, origin);
            stmt.setLong(2, version);
            stmt.executeUpdate();
        }
    }

    /** Returns the version held for {@code origin}, or empty if the origin is unknown. */
    public static Optional<Long> version(Connection conn, String origin) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement(SELECT_VERSION)) {
            stmt.setString(1, origin);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        }
    }

    /** Returns the version held for each origin, ordered by origin ({@code GET /index/versions}). */
    public Map<String, Long> versions() throws StorageException {
        return snapshot("read the index versions", conn -> {
            Map<String, Long> versions = new TreeMap<>();
            try (PreparedStatement stmt = conn.prepareStatement(SELECT_VERSIONS);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    versions.put(rs.getString(1), rs.getLong(2));
                }
            }
            return versions;
        });
    }

    /**
     * Returns at most {@code limit} changes of {@code origin} with a version greater than
     * {@code after}, in version order ({@code GET /index/changes}), all read from one snapshot.
     *
     * <p>{@link ChangePage#upTo()} is the version of the last change when the page is full, so the
     * puller asks again from there; otherwise it is the version held for the origin, which also covers
     * the versions with no change left (superseded or lost).
     *
     * @return the page, or empty if the origin is unknown
     * @throws IllegalArgumentException if {@code after} is negative or {@code limit} is not positive
     */
    public Optional<ChangePage> changesAfter(String origin, long after, int limit) throws StorageException {
        if (after < 0) {
            throw new IllegalArgumentException("after must be 0 or greater but was " + after);
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be 1 or greater but was " + limit);
        }
        return snapshot("read the changes of " + origin, conn -> {
            Optional<Long> held = version(conn, origin);
            if (held.isEmpty()) {
                return Optional.empty();
            }
            List<IndexChange> changes = readChanges(conn, origin, after, limit);
            long upTo = changes.size() == limit ? changes.get(changes.size() - 1).indexVersion() : held.get();
            return Optional.of(new ChangePage(origin, upTo, changes));
        });
    }

    private static List<IndexChange> readChanges(Connection conn, String origin, long after, int limit)
            throws SQLException {
        List<IndexChange> changes = new ArrayList<>();
        try (PreparedStatement stmt = conn.prepareStatement(SELECT_CHANGES)) {
            stmt.setString(1, origin);
            stmt.setLong(2, after);
            stmt.setInt(3, limit);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    changes.add(change(rs));
                }
            }
        }
        List<IndexChange> withPostings = new ArrayList<>(changes.size());
        for (IndexChange change : changes) {
            withPostings.add(change.type() == ChangeType.DELETE ? change
                    : new IndexChange(change.indexVersion(), change.type(), change.indexedAt(), change.book(),
                            postings(conn, change.book().bookId())));
        }
        return withPostings;
    }

    private static IndexChange change(ResultSet rs) throws SQLException {
        int bookId = rs.getInt("book_id");
        long version = rs.getLong("version");
        ChangeType type = ChangeType.fromWireName(rs.getString("type"));
        String indexedAt = rs.getString("indexed_at");
        if (type == ChangeType.DELETE) {
            return IndexChange.delete(version, indexedAt, bookId);
        }
        String title = rs.getString("title");
        if (title == null) {
            throw new SQLException("Change " + version + " upserts book " + bookId + " but the book is missing");
        }
        int year = rs.getInt("year");
        Integer nullableYear = rs.wasNull() ? null : year;
        BookRecord book = new BookRecord(bookId, title, rs.getString("author"), rs.getString("language"), nullableYear);
        return new IndexChange(version, type, indexedAt, book, Map.of());
    }

    private static Map<String, Integer> postings(Connection conn, int bookId) throws SQLException {
        Map<String, Integer> postings = new LinkedHashMap<>();
        try (PreparedStatement stmt = conn.prepareStatement(SELECT_POSTINGS)) {
            stmt.setInt(1, bookId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    postings.put(rs.getString(1), rs.getInt(2));
                }
            }
        }
        return postings;
    }

    /** Runs {@code work} in one read transaction, so every statement sees the same committed state. */
    private <T> T snapshot(String action, SqlWork<T> work) throws StorageException {
        try (Connection conn = Sqlite.open(dbFile)) {
            conn.setAutoCommit(false);
            try {
                return work.run(conn);
            } finally {
                conn.rollback();
            }
        } catch (SQLException e) {
            throw new StorageException("Cannot " + action + " in " + dbFile, e);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }
}
