package com.thescratchers.searchengine.common.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteTest {

    @TempDir
    Path tempDir;

    @Test
    void createsMissingDirectoriesOnCleanStart() throws SQLException {
        Path db = tempDir.resolve("does").resolve("not").resolve("exist").resolve("test.db");

        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE t (x INTEGER)");
        }

        assertTrue(Files.exists(db));
    }

    @Test
    void appliesAgreedPragmas() throws SQLException {
        try (Connection conn = Sqlite.open(tempDir.resolve("pragmas.db"))) {
            assertEquals("wal", pragma(conn, "journal_mode"));
            assertEquals("1", pragma(conn, "synchronous"));          // 1 = NORMAL
            assertEquals(String.valueOf(Sqlite.BUSY_TIMEOUT_MS), pragma(conn, "busy_timeout"));
        }
    }

    @Test
    void readOnlyConnectionSeesCommittedDataButCannotWrite() throws SQLException {
        Path db = tempDir.resolve("ro.db");
        try (Connection conn = Sqlite.open(db); Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE t (x INTEGER)");
            stmt.execute("INSERT INTO t VALUES (42)");
        }

        try (Connection conn = Sqlite.openReadOnly(db); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT x FROM t")) {
                assertTrue(rs.next());
                assertEquals(42, rs.getInt(1));
            }
            assertThrows(SQLException.class, () -> stmt.execute("INSERT INTO t VALUES (7)"));
        }
    }

    @Test
    void readOnlyFailsWhenDatabaseIsMissing() {
        assertThrows(SQLException.class, () -> Sqlite.openReadOnly(tempDir.resolve("missing.db")));
    }

    @Test
    void checkpointEmptiesTheWalWhileAnotherConnectionIsOpen() throws SQLException, IOException {
        Path db = tempDir.resolve("wal.db");
        Path wal = tempDir.resolve("wal.db-wal");
        try (Connection writer = Sqlite.open(db); Statement stmt = writer.createStatement()) {
            stmt.execute("CREATE TABLE t (x INTEGER)");
            try (Connection reader = Sqlite.openReadOnly(db)) {
                assertEquals("wal", pragma(reader, "journal_mode"));
                stmt.execute("INSERT INTO t VALUES (42)");
                assertTrue(Files.size(wal) > 0);

                assertTrue(Sqlite.checkpoint(writer));

                assertEquals(0, Files.size(wal));
            }
        }
    }

    @Test
    void checkpointDoesNotFailWhenItCannotRun() throws SQLException {
        Connection conn = Sqlite.open(tempDir.resolve("closed.db"));
        conn.close();

        assertFalse(Sqlite.checkpoint(conn));
    }

    private static String pragma(Connection conn, String name) throws SQLException {
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery("PRAGMA " + name)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
