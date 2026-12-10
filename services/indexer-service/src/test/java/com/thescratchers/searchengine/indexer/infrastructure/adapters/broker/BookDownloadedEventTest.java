package com.thescratchers.searchengine.indexer.infrastructure.adapters.broker;

import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BookDownloadedEventTest {

    private static BookDownloadedEvent parse(String json) {
        BookDownloadedEvent event = Broker.GSON.fromJson(json, BookDownloadedEvent.class);
        event.validate();
        return event;
    }

    @Test
    void aStage3EventGivesThePathsAndTheLocationsOfTheBook() {
        BookFiles files = parse("""
                {"event":"BookDownloaded","version":1,"book_id":1342,"header_path":"/d/1342.header.txt",
                 "body_path":"/d/1342.body.txt","ingested_at":"2026-12-10T10:00:00Z",
                 "locations":["10.0.0.1:7001","10.0.0.2:7001"]}""").files();

        assertEquals(new BookFiles(1342, Path.of("/d/1342.header.txt"), Path.of("/d/1342.body.txt"),
                List.of("10.0.0.1:7001", "10.0.0.2:7001")), files);
    }

    @Test
    void aStage2EventWithOnlyPathsIsStillAccepted() {
        BookFiles files = parse("""
                {"event":"BookDownloaded","version":1,"book_id":11,"header_path":"/d/11.header.txt",
                 "body_path":"/d/11.body.txt","ingested_at":"2026-12-10T10:00:00Z"}""").files();

        assertEquals(new BookFiles(11, Path.of("/d/11.header.txt"), Path.of("/d/11.body.txt")), files);
    }

    @Test
    void anEventWithOnlyLocationsIsReadFromThem() {
        BookFiles files = parse("""
                {"event":"BookDownloaded","version":1,"book_id":11,"ingested_at":"2026-12-10T10:00:00Z",
                 "locations":["10.0.0.2:7001"]}""").files();

        assertEquals(new BookFiles(11, null, null, List.of("10.0.0.2:7001")), files);
    }

    @Test
    void anEventThatSaysNeitherWhereTheBookIsIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> parse("""
                {"event":"BookDownloaded","version":1,"book_id":11,"ingested_at":"2026-12-10T10:00:00Z"}"""));
        assertThrows(IllegalArgumentException.class, () -> parse("""
                {"event":"BookDownloaded","version":1,"book_id":11,"header_path":"/d/11.header.txt","locations":[]}"""));
    }
}
