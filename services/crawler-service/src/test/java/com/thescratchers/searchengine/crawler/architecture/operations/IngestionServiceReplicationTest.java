package com.thescratchers.searchengine.crawler.architecture.operations;

import com.thescratchers.searchengine.crawler.SampleBooks;
import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import com.thescratchers.searchengine.crawler.architecture.model.IngestResult;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.ports.DocumentReplicas;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A book is recorded and announced only once {@code DATALAKE_REPLICAS} nodes hold it (cluster.md, section 7.2). */
class IngestionServiceReplicationTest {

    private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
    private static final List<String> HOLDERS = List.of("10.0.0.1:7001", "10.0.0.2:7001");

    @TempDir
    Path tempDir;

    private BookDownloader downloader;
    private SqliteIngestionLog log;
    private final List<BookDownloadedEvent> announced = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        String pride = SampleBooks.rawText(1342);
        downloader = new BookDownloader(id -> pride,
                new FileSystemDatalake(tempDir.resolve("datalake"), DatalakeLayout.BOOK_BASED), Clock.fixed(NOW, ZoneOffset.UTC));
        log = new SqliteIngestionLog(tempDir.resolve("datalake/ingestion.db"));
    }

    @Test
    void aReplicatedBookIsRecordedAndAnnouncedWithItsLocations() throws Exception {
        IngestionService service = new IngestionService(downloader, log, announced::add, stored -> HOLDERS);

        service.ingest(1342, "task-1");
        IngestResult again = service.ingest(1342, "task-2");

        assertEquals(HOLDERS, log.findById(1342).orElseThrow().locations());
        assertEquals(IngestResult.STATUS_ALREADY_AVAILABLE, again.status());
        assertEquals(2, announced.size());
        assertEquals(HOLDERS, announced.get(0).locations());
        assertEquals(HOLDERS, announced.get(1).locations());
    }

    @Test
    void aBookThatCannotBeReplicatedIsNeitherRecordedNorAnnounced() throws Exception {
        DocumentReplicas unreachable = stored -> {
            throw new ReplicationException("held by 1 of 2 nodes");
        };
        IngestionService service = new IngestionService(downloader, log, announced::add, unreachable);

        assertThrows(ReplicationException.class, () -> service.ingest(1342, "task-1"));

        assertTrue(announced.isEmpty());
        assertTrue(log.findById(1342).map(IngestionRecord::isAvailable).isEmpty());
    }

    @Test
    void withoutReplicationTheEventHasNoLocations() throws Exception {
        new IngestionService(downloader, log, announced::add).ingest(1342);

        assertEquals(null, announced.get(0).locations());
    }
}
