package com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteIngestionLogTest {

    @Test
    void testRecordAvailableAndQuery(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("datalake/ingestion.db");
        SqliteIngestionLog store = new SqliteIngestionLog(db);

        Instant now = Instant.parse("2026-10-26T12:00:00Z");
        assertTrue(store.findById(1342).isEmpty());
        assertTrue(store.listAvailable().isEmpty());

        store.recordAvailable(1342, "/data/datalake/20261026/12/1342.header.txt", "/data/datalake/20261026/12/1342.body.txt", now);

        assertEquals(List.of(1342), store.listAvailable());

        Optional<IngestionRecord> record = store.findById(1342);
        assertTrue(record.isPresent());
        assertEquals(1342, record.get().bookId());
        assertEquals("available", record.get().status());
        assertTrue(record.get().isAvailable());
        assertEquals("/data/datalake/20261026/12/1342.header.txt", record.get().headerPath());
        assertEquals("/data/datalake/20261026/12/1342.body.txt", record.get().bodyPath());
        assertEquals(now, record.get().ingestedAt());
    }

    @Test
    void testRecordFailed(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("datalake/ingestion.db");
        SqliteIngestionLog store = new SqliteIngestionLog(db);

        Instant now = Instant.parse("2026-10-26T13:00:00Z");
        store.recordFailed(9999, now);

        assertTrue(store.listAvailable().isEmpty());

        Optional<IngestionRecord> record = store.findById(9999);
        assertTrue(record.isPresent());
        assertEquals(9999, record.get().bookId());
        assertEquals("failed", record.get().status());
        assertFalse(record.get().isAvailable());
        assertNull(record.get().headerPath());
        assertNull(record.get().bodyPath());
    }

    @Test
    void testUpsertUpdatesExisting(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("datalake/ingestion.db");
        SqliteIngestionLog store = new SqliteIngestionLog(db);

        Instant t1 = Instant.parse("2026-10-26T10:00:00Z");
        store.recordFailed(5, t1);
        Optional<IngestionRecord> failedRecord = store.findById(5);
        assertTrue(failedRecord.isPresent());
        assertFalse(failedRecord.get().isAvailable());

        Instant t2 = Instant.parse("2026-10-26T11:00:00Z");
        store.recordAvailable(5, "/data/datalake/5.header.txt", "/data/datalake/5.body.txt", t2);
        assertEquals(List.of(5), store.listAvailable());

        Optional<IngestionRecord> record = store.findById(5);
        assertTrue(record.isPresent());
        assertEquals("available", record.get().status());
        assertTrue(record.get().isAvailable());
        assertEquals(t2, record.get().ingestedAt());
    }

    @Test
    void testListAvailableOrdersById(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("datalake/ingestion.db");
        SqliteIngestionLog store = new SqliteIngestionLog(db);

        Instant now = Instant.now();
        store.recordAvailable(1342, "h", "b", now);
        store.recordAvailable(11, "h", "b", now);
        store.recordAvailable(2701, "h", "b", now);
        store.recordFailed(50, now);

        assertEquals(List.of(11, 1342, 2701), store.listAvailable());
    }

    @Test
    void aFailedAttemptDoesNotEraseAnAvailableBook(@TempDir Path tempDir) throws Exception {
        SqliteIngestionLog store = new SqliteIngestionLog(tempDir.resolve("datalake/ingestion.db"));
        Instant ingested = Instant.parse("2026-10-26T12:00:00Z");
        store.recordAvailable(1342, "/dl/1342.header.txt", "/dl/1342.body.txt", ingested);

        assertFalse(store.recordFailed(1342, ingested.plusSeconds(5)));

        IngestionRecord record = store.findById(1342).orElseThrow();
        assertTrue(record.isAvailable());
        assertEquals("/dl/1342.header.txt", record.headerPath());
        assertEquals(ingested, record.ingestedAt());
        assertEquals(List.of(1342), store.listAvailable());
    }

    @Test
    void aSuccessfulAttemptReplacesAnEarlierFailure(@TempDir Path tempDir) throws Exception {
        SqliteIngestionLog store = new SqliteIngestionLog(tempDir.resolve("datalake/ingestion.db"));
        Instant failed = Instant.parse("2026-10-26T12:00:00Z");

        assertTrue(store.recordFailed(1342, failed));
        assertTrue(store.recordFailed(1342, failed.plusSeconds(1)));
        store.recordAvailable(1342, "/dl/1342.header.txt", "/dl/1342.body.txt", failed.plusSeconds(2));

        assertTrue(store.findById(1342).orElseThrow().isAvailable());
    }

    @Test
    void keepsTheLocationsOfABookAndClearsThemOnFailure(@TempDir Path tempDir) throws Exception {
        SqliteIngestionLog store = new SqliteIngestionLog(tempDir.resolve("ingestion.db"));
        Instant now = Instant.parse("2026-12-10T10:00:00Z");

        store.recordAvailable(1342, "/dl/1342.header.txt", "/dl/1342.body.txt", now, List.of("10.0.0.1:7001", "10.0.0.2:7001"));
        store.recordAvailable(11, "/dl/11.header.txt", "/dl/11.body.txt", now);

        assertEquals(List.of("10.0.0.1:7001", "10.0.0.2:7001"), store.findById(1342).orElseThrow().locations());
        assertEquals(List.of(), store.findById(11).orElseThrow().locations());
        assertEquals(List.of(11, 1342), store.listAvailableRecords().stream().map(IngestionRecord::bookId).toList());
    }

    @Test
    void aLogCreatedBeforeStage3GainsTheLocationsColumn(@TempDir Path tempDir) throws Exception {
        Path db = tempDir.resolve("ingestion.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE ingestion_log (book_id INTEGER PRIMARY KEY, status TEXT NOT NULL, "
                    + "header_path TEXT, body_path TEXT, ingested_at TEXT NOT NULL)");
            stmt.execute("INSERT INTO ingestion_log VALUES (11, 'available', '/dl/11.header.txt', '/dl/11.body.txt', "
                    + "'2026-10-26T12:00:00Z')");
        }

        SqliteIngestionLog store = new SqliteIngestionLog(db);
        store.recordAvailable(1342, "/dl/1342.header.txt", "/dl/1342.body.txt", Instant.parse("2026-12-10T10:00:00Z"),
                List.of("10.0.0.1:7001"));

        assertEquals(List.of(), store.findById(11).orElseThrow().locations());
        assertEquals(List.of("10.0.0.1:7001"), store.findById(1342).orElseThrow().locations());
        new SqliteIngestionLog(db);
    }
}
