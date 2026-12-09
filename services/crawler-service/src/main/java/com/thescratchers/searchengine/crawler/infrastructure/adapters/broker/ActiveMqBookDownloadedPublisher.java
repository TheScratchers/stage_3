package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import com.thescratchers.searchengine.crawler.architecture.ports.BookDownloadedPublisher;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.DeliveryMode;
import jakarta.jms.JMSException;
import jakarta.jms.MessageProducer;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * {@link BookDownloadedPublisher} adapter that publishes persistent {@link BookDownloadedEvent}
 * messages to the {@code books.downloaded} ActiveMQ queue.
 *
 * <p>Thread-safe for publishing: manages connection lifecycle lazily, reconnecting if disconnected,
 * and creates short-lived sessions per send.
 */
public final class ActiveMqBookDownloadedPublisher implements BookDownloadedPublisher, AutoCloseable {

    public static final String QUEUE_NAME = "books.downloaded";

    private static final Logger LOG = LoggerFactory.getLogger(ActiveMqBookDownloadedPublisher.class);
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();

    private final ConnectionFactory connectionFactory;
    private final String workerId;
    private Connection connection;

    public ActiveMqBookDownloadedPublisher(ConnectionFactory connectionFactory) {
        this(connectionFactory, null);
    }

    /** @param workerId worker reported in every event ({@code worker_id}), or {@code null} to leave it out */
    public ActiveMqBookDownloadedPublisher(ConnectionFactory connectionFactory, String workerId) {
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
        this.workerId = workerId;
    }

    public static ActiveMqBookDownloadedPublisher fromConfig() {
        String brokerUrl = Config.get("BROKER_URL", "tcp://localhost:61616");
        ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(brokerUrl);
        return new ActiveMqBookDownloadedPublisher(factory, WorkerIdentity.fromConfig().workerId());
    }

    /**
     * Sends a persistent {@link BookDownloadedEvent} to the {@code books.downloaded} queue.
     *
     * @throws EventPublicationException if connecting or publishing to the broker fails; the
     *                                   connection is dropped so that the next call reconnects
     */
    @Override
    public void publish(BookDownloadedEvent event) throws EventPublicationException {
        try {
            send(event);
        } catch (JMSException e) {
            resetConnection();
            throw new EventPublicationException("Broker unavailable while publishing BookDownloaded for book "
                    + event.bookId(), e);
        }
    }

    private void send(BookDownloadedEvent event) throws JMSException {
        Connection conn = getOrCreateConnection();
        try (Session session = conn.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
            Queue queue = session.createQueue(QUEUE_NAME);
            try (MessageProducer producer = session.createProducer(queue)) {
                producer.setDeliveryMode(DeliveryMode.PERSISTENT);
                TextMessage message = session.createTextMessage(GSON.toJson(event.withWorkerId(workerId)));
                producer.send(message);
                LOG.info("Published BookDownloaded event for book {} to queue {}", event.bookId(), QUEUE_NAME);
            }
        }
    }

    private synchronized Connection getOrCreateConnection() throws JMSException {
        if (connection == null) {
            connection = connectionFactory.createConnection();
            connection.start();
        }
        return connection;
    }

    private synchronized void resetConnection() {
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception ignored) {
            }
            connection = null;
        }
    }

    @Override
    public synchronized void close() {
        resetConnection();
    }
}

