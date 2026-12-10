package com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Sqlite;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.ports.IngestionLog;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link IngestionLog} adapter over the {@code ingestion_log} table of {@code datalake/ingestion.db}.
 *
 * <p>Every operation opens and closes its own SQLite connection (WAL mode, see {@link Sqlite#open}),
 * so concurrent threads can share an instance while SQLite serialises the writes. Every
 * {@link SQLException} is reported as a {@link StorageException}, the exception of the port.
 *
 * <p>The {@code locations} column (comma-separated {@code host:port} of the crawlers that hold the
 * book, documents/cluster.md section 7.2) is added to a log created before Stage 3 when it opens.
 */
public final class SqliteIngestionLog implements IngestionLog {

    /** File name of the ingestion log inside the datalake. */
    public static final String FILE_NAME = "ingestion.db";

    private static final String DDL = "CREATE TABLE IF NOT EXISTS ingestion_log ("
            + "book_id INTEGER PRIMARY KEY, "
            + "status TEXT NOT NULL, "
            + "header_path TEXT, "
            + "body_path TEXT, "
            + "ingested_at TEXT NOT NULL, "
            + "locations TEXT)";

    private static final String UPSERT_AVAILABLE =
            "INSERT OR REPLACE INTO ingestion_log(book_id, status, header_path, body_path, ingested_at, locations) "
            + "VALUES (?, 'available', ?, ?, ?, ?)";

    /**
     * Records a failure unless the book is already available: a failed attempt never hides files
     * that another attempt has completed. The check and the write are one statement, so it holds
     * even when both attempts run concurrently in different threads or processes.
     */
    private static final String UPSERT_FAILED =
            "INSERT INTO ingestion_log(book_id, status, header_path, body_path, ingested_at) "
            + "VALUES (?, 'failed', NULL, NULL, ?) "
            + "ON CONFLICT(book_id) DO UPDATE SET status = excluded.status, header_path = NULL, "
            + "body_path = NULL, ingested_at = excluded.ingested_at, locations = NULL "
            + "WHERE ingestion_log.status <> 'available'";

    private static final String COLUMNS = "book_id, status, header_path, body_path, ingested_at, locations";

    private static final String SELECT_BY_ID = "SELECT " + COLUMNS + " FROM ingestion_log WHERE book_id = ?";

    private static final String SELECT_AVAILABLE =
            "SELECT " + COLUMNS + " FROM ingestion_log WHERE status = 'available' ORDER BY book_id ASC";

    private final Path dbFile;

    /**
     * Opens the log at {@code dbFile}, creating its directories and schema if missing.
     *
     * @throws StorageException if SQLite cannot be opened or the schema cannot be created
     */
    public SqliteIngestionLog(Path dbFile) throws StorageException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile");
        run("create the ingestion log schema", conn -> {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(DDL);
                if (!hasLocationsColumn(stmt)) {
                    stmt.execute("ALTER TABLE ingestion_log ADD COLUMN locations TEXT");
                }
            }
            return null;
        });
    }

    @Override
    public void recordAvailable(int bookId, String headerPath, String bodyPath, Instant ingestedAt,
                                List<String> locations) throws StorageException {
        run("record book " + bookId + " as available", conn -> {
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_AVAILABLE)) {
                ps.setInt(1, bookId);
                ps.setString(2, headerPath);
                ps.setString(3, bodyPath);
                ps.setString(4, ingestedAt.toString());
                ps.setString(5, locations == null || locations.isEmpty() ? null : String.join(",", locations));
                return ps.executeUpdate();
            }
        });
    }

    @Override
    public boolean recordFailed(int bookId, Instant attemptedAt) throws StorageException {
        return run("record book " + bookId + " as failed", conn -> {
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_FAILED)) {
                ps.setInt(1, bookId);
                ps.setString(2, attemptedAt.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    @Override
    public Optional<IngestionRecord> findById(int bookId) throws StorageException {
        return run("read book " + bookId, conn -> {
            try (PreparedStatement ps = conn.prepareStatement(SELECT_BY_ID)) {
                ps.setInt(1, bookId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    return Optional.of(readRow(rs));
                }
            }
        });
    }

    @Override
    public List<IngestionRecord> listAvailableRecords() throws StorageException {
        return run("list the available books", conn -> {
            try (PreparedStatement ps = conn.prepareStatement(SELECT_AVAILABLE);
                 ResultSet rs = ps.executeQuery()) {
                List<IngestionRecord> records = new ArrayList<>();
                while (rs.next()) {
                    records.add(readRow(rs));
                }
                return Collections.unmodifiableList(records);
            }
        });
    }

    private static IngestionRecord readRow(ResultSet rs) throws SQLException {
        String locations = rs.getString("locations");
        return new IngestionRecord(rs.getInt("book_id"), rs.getString("status"), rs.getString("header_path"),
                rs.getString("body_path"), Instant.parse(rs.getString("ingested_at")),
                locations == null || locations.isBlank() ? List.of() : Arrays.asList(locations.split(",")));
    }

    private static boolean hasLocationsColumn(Statement stmt) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(ingestion_log)")) {
            while (rs.next()) {
                if ("locations".equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Runs {@code work} on a new connection in auto-commit mode. */
    private <T> T run(String action, SqlWork<T> work) throws StorageException {
        try (Connection conn = Sqlite.open(dbFile)) {
            return work.run(conn);
        } catch (SQLException e) {
            throw new StorageException("Cannot " + action + " in " + dbFile, e);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }
}
