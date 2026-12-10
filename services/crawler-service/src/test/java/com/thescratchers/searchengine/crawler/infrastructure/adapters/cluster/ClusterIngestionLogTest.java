package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClusterIngestionLogTest {

    private static final Instant T = Instant.parse("2026-12-10T10:00:00Z");

    @TempDir
    Path tempDir;

    private FakeConsul consul;
    private CrawlerNode self;
    private CrawlerNode n2;
    private ClusterIngestionLog log;

    @BeforeEach
    void setUp() throws Exception {
        consul = new FakeConsul();
        self = new CrawlerNode(tempDir.resolve("n1"), "n1", "n1-w1");
        n2 = new CrawlerNode(tempDir.resolve("n2"), "n2", "n2-w1");
        ConsulCatalog.Instance dead = new ConsulCatalog.Instance("n3-w1", "n3", "127.0.0.1", 1);
        consul.crawlers(self.instance(), dead, n2.instance());
        log = new ClusterIngestionLog(self.log, consul.catalog(), new DocumentsClient(), "n1-w1");
    }

    @AfterEach
    void tearDown() {
        self.close();
        n2.close();
        consul.close();
    }

    @Test
    void aBookHeldOnlyByAnotherNodeIsFoundThereWithItsLocations() throws Exception {
        n2.log.recordAvailable(1342, "/n2/1342.header.txt", "/n2/1342.body.txt", T, List.of("h1:7001", "h2:7001"));

        IngestionRecord record = log.findById(1342).orElseThrow();

        assertTrue(record.isAvailable());
        assertEquals(T, record.ingestedAt());
        assertEquals(List.of("h1:7001", "h2:7001"), record.locations());
        assertNull(record.headerPath());
    }

    @Test
    void aBookHeldHereIsAnsweredWithoutAskingOtherNodes() throws Exception {
        self.log.recordAvailable(11, "/n1/11.header.txt", "/n1/11.body.txt", T, List.of("h1:7001"));

        assertEquals("/n1/11.header.txt", log.findById(11).orElseThrow().headerPath());
    }

    @Test
    void aFailureHereDoesNotHideACopyOnAnotherNode() throws Exception {
        self.log.recordFailed(5, T);
        n2.log.recordAvailable(5, "/n2/5.header.txt", "/n2/5.body.txt", T, List.of("h2:7001"));

        assertTrue(log.findById(5).orElseThrow().isAvailable());
    }

    @Test
    void anUnknownBookIsNotFound() throws Exception {
        assertEquals(Optional.empty(), log.findById(999));
        self.log.recordFailed(5, T);
        assertFalse(log.findById(5).orElseThrow().isAvailable());
    }

    @Test
    void listingMergesEveryNodeAndItsLocations() throws Exception {
        self.log.recordAvailable(11, "/n1/11.header.txt", "/n1/11.body.txt", T, List.of("h1:7001", "h2:7001"));
        n2.log.recordAvailable(11, "/n2/11.header.txt", "/n2/11.body.txt", T, List.of("h1:7001", "h3:7001"));
        n2.log.recordAvailable(1342, "/n2/1342.header.txt", "/n2/1342.body.txt", T, List.of("h2:7001"));

        List<IngestionRecord> records = log.listAvailableRecords();

        assertEquals(List.of(11, 1342), records.stream().map(IngestionRecord::bookId).toList());
        assertEquals(List.of("h1:7001", "h2:7001", "h3:7001"), records.get(0).locations());
        assertEquals("/n1/11.header.txt", records.get(0).headerPath());
        assertEquals(List.of(11, 1342), log.listAvailable());
    }

    @Test
    void writesStayOnThisNode() throws Exception {
        log.recordAvailable(7, "/n1/7.header.txt", "/n1/7.body.txt", T, List.of("h1:7001"));

        assertTrue(self.log.findById(7).isPresent());
        assertTrue(n2.log.findById(7).isEmpty());
    }
}
