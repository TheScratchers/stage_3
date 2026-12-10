package com.thescratchers.searchengine.broker;

import jakarta.jms.Connection;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.broker.BrokerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class BrokerQueuesTest {

    @TempDir
    Path tempDir;

    private BrokerService broker;
    private String url;

    @BeforeEach
    void startBroker() throws Exception {
        broker = BrokerApp.start("tcp://127.0.0.1:0", tempDir.resolve("n1"));
        url = broker.getTransportConnectors().get(0).getPublishableConnectString();
    }

    @AfterEach
    void stopBroker() throws Exception {
        broker.stop();
        broker.waitUntilStopped();
    }

    @Test
    void countsTheWaitingMessagesWithoutTakingThem() throws Exception {
        try (Connection conn = new ActiveMQConnectionFactory(url).createConnection();
             Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer crawl = session.createProducer(session.createQueue("crawl.requests"));
             MessageProducer dlq = session.createProducer(session.createQueue("ActiveMQ.DLQ"))) {
            for (int book : List.of(11, 1342, 84)) {
                crawl.send(session.createTextMessage("{\"book_id\":" + book + "}"));
            }
            dlq.send(session.createTextMessage("{\"book_id\":99}"));
        }

        assertEquals(Map.of("crawl.requests", 3, "books.downloaded", 0, "ActiveMQ.DLQ", 1),
                BrokerQueues.depth(url, BrokerQueues.DEFAULT_QUEUES));

        // Browsing left them in place.
        try (Connection conn = new ActiveMQConnectionFactory(url).createConnection();
             Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageConsumer consumer = session.createConsumer(session.createQueue("crawl.requests"))) {
            conn.start();
            for (int i = 0; i < 3; i++) {
                assertNotNull(consumer.receive(2000));
            }
        }
    }
}
