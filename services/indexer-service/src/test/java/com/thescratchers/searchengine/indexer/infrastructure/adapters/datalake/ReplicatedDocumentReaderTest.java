package com.thescratchers.searchengine.indexer.infrastructure.adapters.datalake;

import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.indexer.IngestionLogFixture;
import com.thescratchers.searchengine.indexer.architecture.model.BookContent;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplicatedDocumentReaderTest {

    private FakeCrawlers cluster;
    private ReplicatedDocumentReader reader;

    @BeforeEach
    void setUp() throws IOException {
        cluster = new FakeCrawlers();
        reader = new ReplicatedDocumentReader(new FileSystemDocumentReader(), new DocumentsClient());
    }

    @AfterEach
    void tearDown() {
        cluster.close();
    }

    @Test
    void readsTheLocalFilesWhenTheBookIsOnThisNode() throws IOException {
        Path header = IngestionLogFixture.SAMPLES.resolve("1342.header.txt");
        Path body = IngestionLogFixture.SAMPLES.resolve("1342.body.txt");

        BookContent content = reader.read(new BookFiles(1342, header, body, List.of("127.0.0.1:1")));

        assertEquals(Files.readString(header), content.header());
        assertEquals(Files.readString(body), content.body());
    }

    @Test
    void readsFromTheFirstReplicaThatAnswersWhenTheBookIsNotHere() throws IOException {
        FakeCrawlers.Crawler n2 = cluster.crawler("n2").holds(1342, "Title: Pride", "It is a truth", List.of());

        BookContent content = reader.read(new BookFiles(1342, Path.of("/elsewhere/1342.header.txt"),
                Path.of("/elsewhere/1342.body.txt"), List.of("127.0.0.1:1", n2.location())));

        assertEquals("Title: Pride", content.header());
        assertEquals("It is a truth", content.body());
    }

    @Test
    void failsWhenNoReplicaCanBeRead() throws IOException {
        FakeCrawlers.Crawler empty = cluster.crawler("n2");

        IOException e = assertThrows(IOException.class,
                () -> reader.read(new BookFiles(1342, null, null, List.of("127.0.0.1:1", empty.location()))));

        assertTrue(e.getMessage().contains("no replica could be read"), e.getMessage());
        assertThrows(IOException.class, () -> reader.read(new BookFiles(1342, null, null, List.of())));
    }
}
