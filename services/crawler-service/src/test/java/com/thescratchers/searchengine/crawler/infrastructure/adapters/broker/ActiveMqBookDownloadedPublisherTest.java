package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import jakarta.jms.Connection;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActiveMqBookDownloadedPublisherTest {

    @Test
    void testPublishEventToQueue() throws Exception {
        String brokerUrl = "vm://localhost?broker.persistent=false";
        ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(brokerUrl);

        try (ActiveMqBookDownloadedPublisher publisher = new ActiveMqBookDownloadedPublisher(factory)) {
            Instant now = Instant.parse("2026-10-26T14:00:00Z");
            BookDownloadedEvent event = BookDownloadedEvent.of(1342, "datalake/1342.header.txt", "datalake/1342.body.txt", now);

            publisher.publish(event);

            // Read back from queue using a test consumer
            try (Connection conn = factory.createConnection()) {
                conn.start();
                try (Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
                    Queue queue = session.createQueue(ActiveMqBookDownloadedPublisher.QUEUE_NAME);
                    try (MessageConsumer consumer = session.createConsumer(queue)) {
                        Message received = consumer.receive(3000);
                        assertNotNull(received, "Message should be in queue");
                        assertTrue(received instanceof TextMessage);
                        String text = ((TextMessage) received).getText();
                        assertTrue(text.contains("\"event\":\"BookDownloaded\""));
                        assertTrue(text.contains("\"book_id\":1342"));
                        assertTrue(text.contains("\"header_path\":\"datalake/1342.header.txt\""));
                        assertTrue(text.contains("\"body_path\":\"datalake/1342.body.txt\""));
                        assertTrue(text.contains("\"ingested_at\":\"2026-10-26T14:00:00Z\""));
                    }
                }
            }
        }
    }

    @Test
    void withAFailoverUrlAndNoBrokerAPublishFailsInsteadOfBlockingTheRequest() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String cluster = "failover:(tcp://127.0.0.1:" + closedPort + ")?randomize=false&priorityBackup=true";
        BookDownloadedEvent event = BookDownloadedEvent.of(1342, "datalake/1342.header.txt", "datalake/1342.body.txt",
                Instant.parse("2026-10-26T14:00:00Z"));

        try (ActiveMqBookDownloadedPublisher publisher = ActiveMqBookDownloadedPublisher.forBrokerUrl(cluster)) {
            assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> assertThrows(EventPublicationException.class, () -> publisher.publish(event)));
        }
    }
}
