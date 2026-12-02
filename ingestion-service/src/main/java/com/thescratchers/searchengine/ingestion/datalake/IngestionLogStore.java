package com.thescratchers.searchengine.ingestion.datalake;

import com.thescratchers.searchengine.common.Config;
import com.thescratchers.searchengine.common.Sqlite;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Storage and query interface for the {@code ingestion_log} table in {@code datalake/ingestion.db}.
 *
 * <p>Tracks whether books are available or failed in the datalake. Every operation opens and closes
 * its own SQLite connection with WAL mode enabled via {@link Sqlite#open}, allowing concurrent
 * thread execution while SQLite serialises write transactions.
 */
public final class IngestionLogStore {

    private static final String DDL = "CREATE TABLE IF NOT EXISTS ingestion_log ("
            + "book_id INTEGER PRIMARY KEY, "
            + "status TEXT NOT NULL, "
            + "header_path TEXT, "
            + "body_path TEXT, "
            + "ingested_at TEXT NOT NULL)";

    private static final String UPSERT_AVAILABLE =
            "INSERT OR REPLACE INTO ingestion_log(book_id, status, header_path, body_path, ingested_at) "
            + "VALUES (?, 'available', ?, ?, ?)";

    /**
     * Records a failure unless the book is already available: a failed attempt never hides files
     * that another attempt has completed. The check and the write are one statement, so it holds
     * even when both attempts run concurrently in different threads or processes.
     */
    private static final String UPSERT_FAILED =
            "INSERT INTO ingestion_log(book_id, status, header_path, body_path, ingested_at) "
            + "VALUES (?, 'failed', NULL, NULL, ?) "
            + "ON CONFLICT(book_id) DO UPDATE SET status = excluded.status, header_path = NULL, "
            + "body_path = NULL, ingested_at = excluded.ingested_at "
            + "WHERE ingestion_log.status <> 'available'";

    private static final String SELECT_BY_ID =
            "SELECT book_id, status, header_path, body_path, ingested_at FROM ingestion_log WHERE book_id = ?";

    private static final String SELECT_AVAILABLE_IDS =
            "SELECT book_id FROM ingestion_log WHERE status = 'available' ORDER BY book_id ASC";

    private final Path dbFile;

    /**
     * Initializes the store at {@code dbFile}, creating directories and the schema if missing.
     *
     * @param dbFile path to {@code ingestion.db}
     * @throws SQLException if opening SQLite or executing the DDL fails
     */
    public IngestionLogStore(Path dbFile) throws SQLException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile");
        try (Connection conn = Sqlite.open(dbFile);
             Statement stmt = conn.createStatement()) {
            stmt.execute(DDL);
        }
    }

    /** Creates an {@link IngestionLogStore} pointing to {@code <DATA_DIR>/datalake/ingestion.db}. */
    public static IngestionLogStore fromConfig() throws SQLException {
        return new IngestionLogStore(Config.datalakeDir().resolve("ingestion.db"));
    }

    /**
     * Records or updates a book as {@code 'available'}.
     *
     * @param bookId     Project Gutenberg book id
     * @param headerPath absolute path to the header file
     * @param bodyPath   absolute path to the body file
     * @param ingestedAt timestamp of successful ingestion
     * @throws SQLException if the database write fails
     */
    public void recordAvailable(int bookId, String headerPath, String bodyPath, Instant ingestedAt) throws SQLException {
        try (Connection conn = Sqlite.open(dbFile);
             PreparedStatement ps = conn.prepareStatement(UPSERT_AVAILABLE)) {
            ps.setInt(1, bookId);
            ps.setString(2, headerPath);
            ps.setString(3, bodyPath);
            ps.setString(4, ingestedAt.toString());
            ps.executeUpdate();
        }
    }

    /**
     * Records a book as {@code 'failed'}, unless it is already {@code 'available'}: a failed attempt
     * that overlaps a successful one (another request, thread or replica) must not erase the
     * availability that the successful one recorded.
     *
     * @param bookId     Project Gutenberg book id
     * @param ingestedAt timestamp of failed ingestion attempt
     * @return {@code true} if the failure was recorded, {@code false} if the book stays available
     * @throws SQLException if the database write fails
     */
    public boolean recordFailed(int bookId, Instant ingestedAt) throws SQLException {
        try (Connection conn = Sqlite.open(dbFile);
             PreparedStatement ps = conn.prepareStatement(UPSERT_FAILED)) {
            ps.setInt(1, bookId);
            ps.setString(2, ingestedAt.toString());
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Finds the ingestion record for {@code bookId}, if present.
     *
     * @param bookId Project Gutenberg book id
     * @return the record if found, otherwise empty
     * @throws SQLException if querying the database fails
     */
    public Optional<IngestionRecord> findById(int bookId) throws SQLException {
        try (Connection conn = Sqlite.open(dbFile);
             PreparedStatement ps = conn.prepareStatement(SELECT_BY_ID)) {
            ps.setInt(1, bookId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String status = rs.getString("status");
                    String header = rs.getString("header_path");
                    String body = rs.getString("body_path");
                    String ingestedAtStr = rs.getString("ingested_at");
                    Instant ingestedAt = Instant.parse(ingestedAtStr);
                    return Optional.of(new IngestionRecord(bookId, status, header, body, ingestedAt));
                }
                return Optional.empty();
            }
        }
    }

    /** Returns all book IDs currently marked as {@code 'available'}, ordered ascending. */
    public List<Integer> listAvailable() throws SQLException {
        try (Connection conn = Sqlite.open(dbFile);
             PreparedStatement ps = conn.prepareStatement(SELECT_AVAILABLE_IDS);
             ResultSet rs = ps.executeQuery()) {
            List<Integer> list = new ArrayList<>();
            while (rs.next()) {
                list.add(rs.getInt(1));
            }
            return Collections.unmodifiableList(list);
        }
    }
}

