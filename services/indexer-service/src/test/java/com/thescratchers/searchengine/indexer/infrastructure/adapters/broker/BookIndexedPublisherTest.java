package com.thescratchers.searchengine.indexer.infrastructure.adapters.broker;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;
import com.thescratchers.searchengine.indexer.architecture.model.IndexVersion;
import jakarta.jms.MessageConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class BookIndexedPublisherTest {

    @TempDir
    Path tempDir;

    @Test
    void publishesBookIndexedOnTheTopic() throws Exception {
        try (TestBroker broker = new TestBroker(tempDir);
             BookIndexedPublisher publisher = new BookIndexedPublisher(broker.url())) {
            MessageConsumer indexed = broker.subscribeIndexed();

            publisher.onIndexed(new IndexResult(1342, 6730, 128559));

            JsonObject event = JsonParser.parseString(TestBroker.text(indexed.receive(30_000))).getAsJsonObject();
            assertEquals("BookIndexed", event.get("event").getAsString());
            assertEquals(1342, event.get("book_id").getAsInt());
            assertEquals(6730, event.get("terms").getAsInt());
            assertFalse(event.has("index_origin"), "a result without a version leaves the Design A fields out");
            assertFalse(event.has("index_version"));
        }
    }

    @Test
    void aVersionedChangeCarriesItsOriginAndVersion() throws Exception {
        try (TestBroker broker = new TestBroker(tempDir);
             BookIndexedPublisher publisher = new BookIndexedPublisher(broker.url(), "n1-w1")) {
            MessageConsumer indexed = broker.subscribeIndexed();

            publisher.onIndexed(new IndexResult(1342, 6730, 128559, new IndexVersion("n1-w1:3f2a", 42)));

            JsonObject event = JsonParser.parseString(TestBroker.text(indexed.receive(30_000))).getAsJsonObject();
            assertEquals("n1-w1:3f2a", event.get("index_origin").getAsString());
            assertEquals(42, event.get("index_version").getAsLong());
            assertEquals("n1-w1", event.get("worker_id").getAsString());
        }
    }

    @Test
    void aBrokerThatIsDownDoesNotFailOrBlockTheCaller() throws Exception {
        String unreachable;
        try (TestBroker broker = new TestBroker(tempDir)) {
            unreachable = broker.url();
        }

        try (BookIndexedPublisher publisher = new BookIndexedPublisher(unreachable)) {
            assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> publisher.onIndexed(new IndexResult(1342, 6730, 128559)));
        }
    }

    @Test
    void withAFailoverUrlAndNoBrokerThePublisherGivesUpInsteadOfWaiting() throws Exception {
        String unreachable;
        try (TestBroker broker = new TestBroker(tempDir)) {
            unreachable = broker.url();
        }

        String cluster = "failover:(" + unreachable + ")?randomize=false&priorityBackup=true";
        try (BookIndexedPublisher publisher = new BookIndexedPublisher(cluster)) {
            assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> publisher.onIndexed(new IndexResult(1342, 6730, 128559)));
        }
    }

    @Test
    void withTheFirstBrokerDownThePublisherReachesTheSecond() throws Exception {
        String down;
        try (TestBroker gone = new TestBroker(tempDir.resolve("gone"))) {
            down = gone.url();
        }
        try (TestBroker broker = new TestBroker(tempDir.resolve("up"));
             BookIndexedPublisher publisher = new BookIndexedPublisher(
                     "failover:(" + down + "," + broker.url() + ")?randomize=false&priorityBackup=true")) {
            MessageConsumer indexed = broker.subscribeIndexed();

            publisher.onIndexed(new IndexResult(1342, 6730, 128559));

            JsonObject event = JsonParser.parseString(TestBroker.text(indexed.receive(30_000))).getAsJsonObject();
            assertEquals(1342, event.get("book_id").getAsInt());
        }
    }
}
