package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.indexer.IngestionLogFixture;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClusterBookSourceTest {

    @TempDir
    Path tempDir;

    private FakeCrawlers cluster;
    private Path db;
    private ClusterBookSource source;

    @BeforeEach
    void setUp() throws Exception {
        cluster = new FakeCrawlers();
        db = tempDir.resolve("ingestion.db");
        source = new ClusterBookSource(new IngestionLogReader(db), cluster.catalog(), new DocumentsClient());
    }

    @AfterEach
    void tearDown() {
        cluster.close();
    }

    @Test
    void aBookStoredHereKeepsItsLocalPaths() throws Exception {
        new IngestionLogFixture(db).available(1342);

        assertEquals(IngestionLogFixture.SAMPLES.resolve("1342.header.txt"),
                source.find(1342).orElseThrow().headerFile());
    }

    @Test
    void aBookStoredOnlyOnOtherNodesIsFoundWithItsLocations() throws Exception {
        cluster.deadCrawler("n3");
        cluster.crawler("n2").holds(11, "h", "b", List.of("10.0.0.1:7001", "10.0.0.2:7001"));

        assertEquals(Optional.of(new BookFiles(11, null, null, List.of("10.0.0.1:7001", "10.0.0.2:7001"))),
                source.find(11));
        assertEquals(Optional.empty(), source.find(999));
    }

    @Test
    void listingMergesThisNodeAndEveryCrawler() throws Exception {
        new IngestionLogFixture(db).available(1342);
        cluster.deadCrawler("n3");
        cluster.crawler("n1").holds(1342, "h", "b", List.of("10.0.0.1:7001", "10.0.0.2:7001"));
        cluster.crawler("n2").holds(1342, "h", "b", List.of("10.0.0.2:7001")).holds(11, "h", "b", List.of("10.0.0.2:7001"));

        List<BookFiles> books = source.listAvailable();

        assertEquals(List.of(11, 1342), books.stream().map(BookFiles::bookId).toList());
        assertEquals(List.of("10.0.0.1:7001", "10.0.0.2:7001"), books.get(1).locations());
        assertEquals(IngestionLogFixture.SAMPLES.resolve("1342.header.txt"), books.get(1).headerFile());
    }
}
