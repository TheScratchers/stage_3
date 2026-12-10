package com.thescratchers.searchengine.broker;

import jakarta.jms.Connection;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.broker.BrokerService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BrokerDrainTest {

    @TempDir
    Path tempDir;

    private BrokerService n1;
    private BrokerService n2;

    @BeforeEach
    void startBrokers() throws Exception {
        n1 = BrokerApp.start("tcp://127.0.0.1:0", tempDir.resolve("n1"));
        n2 = BrokerApp.start("tcp://127.0.0.1:0", tempDir.resolve("n2"));
    }

    @AfterEach
    void stopBrokers() throws Exception {
        for (BrokerService broker : List.of(n1, n2)) {
            broker.stop();
            broker.waitUntilStopped();
        }
    }

    private static String url(BrokerService broker) throws Exception {
        return broker.getTransportConnectors().get(0).getPublishableConnectString();
    }

    @Test
    void movesEveryQueuedMessageWithItsGroupAndProperties() throws Exception {
        try (Connection conn = new ActiveMQConnectionFactory(url(n2)).createConnection();
             Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer crawl = session.createProducer(session.createQueue("crawl.requests"));
             MessageProducer downloaded = session.createProducer(session.createQueue("books.downloaded"))) {
            for (int book : List.of(11, 1342)) {
                TextMessage request = session.createTextMessage("{\"book_id\":" + book + "}");
                request.setStringProperty("JMSXGroupID", "book-" + book);
                request.setStringProperty("task_id", "task-" + book);
                crawl.send(request);
            }
            downloaded.send(session.createTextMessage("{\"event\":\"BookDownloaded\",\"book_id\":84}"));
        }

        Map<String, Integer> moved = BrokerDrain.drain(url(n2), url(n1), BrokerDrain.DEFAULT_QUEUES);

        assertEquals(Map.of("crawl.requests", 2, "books.downloaded", 1), moved);
        List<Message> onN1 = receiveAll(url(n1), "crawl.requests");
        assertEquals(List.of("{\"book_id\":11}", "{\"book_id\":1342}"),
                onN1.stream().map(BrokerDrainTest::text).toList());
        assertEquals("book-11", onN1.get(0).getStringProperty("JMSXGroupID"));
        assertEquals("task-11", onN1.get(0).getStringProperty("task_id"));
        assertEquals(1, receiveAll(url(n1), "books.downloaded").size());
        assertEquals(List.of(), receiveAll(url(n2), "crawl.requests"));
        assertEquals(List.of(), receiveAll(url(n2), "books.downloaded"));
    }

    @Test
    void anEmptyBrokerMovesNothing() throws Exception {
        assertEquals(Map.of("crawl.requests", 0, "books.downloaded", 0),
                BrokerDrain.drain(url(n2), url(n1), BrokerDrain.DEFAULT_QUEUES));
        try (Connection conn = new ActiveMQConnectionFactory(url(n1)).createConnection()) {
            conn.start();
            Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE);
            MessageConsumer consumer = session.createConsumer(session.createQueue("crawl.requests"));
            assertNull(consumer.receive(200));
        }
    }

    private static List<Message> receiveAll(String url, String queue) throws Exception {
        List<Message> messages = new ArrayList<>();
        try (Connection conn = new ActiveMQConnectionFactory(url).createConnection()) {
            conn.start();
            Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE);
            MessageConsumer consumer = session.createConsumer(session.createQueue(queue));
            Message message;
            while ((message = consumer.receive(500)) != null) {
                messages.add(message);
            }
        }
        return messages;
    }

    private static String text(Message message) {
        try {
            return ((TextMessage) message).getText();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
