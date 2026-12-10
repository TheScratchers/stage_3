package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.model.SplitBook;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpDocumentReplicasTest {

    private static final Instant INGESTED = Instant.parse("2026-12-10T10:00:00Z");
    private static final WorkerIdentity SELF = new WorkerIdentity("n1", "n1-w1", "127.0.0.1");
    private static final String SELF_LOCATION = "127.0.0.1:7001";

    @TempDir
    Path tempDir;

    private FakeConsul consul;
    private final List<CrawlerNode> nodes = new ArrayList<>();
    private StoredBook stored;

    @BeforeEach
    void setUp() throws Exception {
        consul = new FakeConsul();
        stored = new FileSystemDatalake(tempDir.resolve("self"), DatalakeLayout.BOOK_BASED)
                .store(1342, new SplitBook("Title: Pride and Prejudice", "It is a truth universally acknowledged"), INGESTED);
    }

    @AfterEach
    void tearDown() {
        nodes.forEach(CrawlerNode::close);
        consul.close();
    }

    private CrawlerNode node(String node, String workerId) throws Exception {
        CrawlerNode crawler = new CrawlerNode(tempDir.resolve(workerId), node, workerId);
        nodes.add(crawler);
        return crawler;
    }

    private HttpDocumentReplicas replicas(int count) {
        return new HttpDocumentReplicas(consul.catalog(), new DocumentsClient(), SELF, SELF_LOCATION, count);
    }

    @Test
    void withOneReplicaTheBookStaysHereAndConsulIsNotAsked() throws Exception {
        assertEquals(List.of(SELF_LOCATION), replicas(1).replicate(stored));
        assertEquals(0, consul.requests());
    }

    @Test
    void storesTheBookOnACrawlerOfAnotherNodeNeverOnThisNode() throws Exception {
        CrawlerNode sameNode = node("n1", "n1-w2");
        CrawlerNode otherNode = node("n2", "n2-w1");
        consul.crawlers(sameNode.instance(), otherNode.instance());

        List<String> holders = replicas(2).replicate(stored);

        assertEquals(List.of(SELF_LOCATION, otherNode.location()), holders);
        IngestionRecord replica = otherNode.log.findById(1342).orElseThrow();
        assertTrue(replica.isAvailable());
        assertEquals(INGESTED, replica.ingestedAt());
        assertEquals(List.of(SELF_LOCATION, otherNode.location()), replica.locations());
        assertEquals("It is a truth universally acknowledged",
                Files.readString(Path.of(replica.bodyPath()), StandardCharsets.UTF_8));
        assertTrue(sameNode.log.findById(1342).isEmpty());
    }

    @Test
    void aNodeThatDoesNotAnswerIsSkippedForTheNextOne() throws Exception {
        CrawlerNode n3 = node("n3", "n3-w1");
        ConsulCatalog.Instance deadN2 = new ConsulCatalog.Instance("n2-w1", "n2", "127.0.0.1", 1);
        consul.crawlers(deadN2, n3.instance());

        List<String> holders = replicas(2).replicate(stored);

        assertEquals(List.of(SELF_LOCATION, n3.location()), holders);
    }

    @Test
    void failsWhenNotEnoughNodesCanHoldTheBook() throws Exception {
        CrawlerNode n2 = node("n2", "n2-w1");
        consul.crawlers(n2.instance());

        ReplicationException e = assertThrows(ReplicationException.class, () -> replicas(3).replicate(stored));

        assertTrue(e.getMessage().contains("held by 2 of 3 nodes"), e.getMessage());
    }

    @Test
    void withoutOtherNodesTheBookCannotBeReplicated() {
        assertThrows(ReplicationException.class, () -> replicas(2).replicate(stored));
    }

    @Test
    void booksSpreadOverTheNodes() {
        long preferN2 = java.util.stream.IntStream.rangeClosed(1, 1000)
                .filter(book -> HttpDocumentReplicas.weight("n2", book) > HttpDocumentReplicas.weight("n3", book))
                .count();

        assertTrue(preferN2 > 400 && preferN2 < 600, "n2 preferred for " + preferN2 + " of 1000 books");
    }
}
