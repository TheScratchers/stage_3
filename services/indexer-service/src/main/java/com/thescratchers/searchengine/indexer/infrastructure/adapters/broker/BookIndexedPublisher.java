package com.thescratchers.searchengine.indexer.infrastructure.adapters.broker;

import com.thescratchers.searchengine.common.infrastructure.BrokerUrls;
import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexListener;
import jakarta.jms.Connection;
import jakarta.jms.DeliveryMode;
import jakarta.jms.JMSException;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes {@code BookIndexed} on the {@code books.indexed} topic for books indexed through the
 * administrative HTTP endpoints, so that Search refreshes its cached filter values as it does for
 * books indexed from the queue.
 *
 * <p>It runs inside an HTTP request after the book has been committed, so it must neither fail
 * nor block that request: it gives up after {@value #TIMEOUT_MS} ms (a {@code failover:} URL gets
 * {@code timeout=3000}, see {@link BrokerUrls#forPublisher}), logs the problem and drops the
 * connection so that the next publication tries again. Search does not lose correctness, only the freshness of its filter
 * cache until the next event. Thread-safe: publications are serialised on the shared connection.
 */
public final class BookIndexedPublisher implements IndexListener, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(BookIndexedPublisher.class);
    private static final int TIMEOUT_MS = BrokerUrls.PUBLISH_TIMEOUT_MS;

    private final ActiveMQConnectionFactory factory;
    private final String workerId;
    private Connection connection;

    /** @param brokerUrl broker URL ({@code BROKER_URL}), direct or {@code failover:} */
    public BookIndexedPublisher(String brokerUrl) {
        this(brokerUrl, null);
    }

    /** @param workerId worker reported in every event ({@code worker_id}), or {@code null} to leave it out */
    public BookIndexedPublisher(String brokerUrl, String workerId) {
        this.workerId = workerId;
        this.factory = new ActiveMQConnectionFactory(BrokerUrls.forPublisher(brokerUrl));
        this.factory.setConnectResponseTimeout(TIMEOUT_MS);
        this.factory.setSendTimeout(TIMEOUT_MS);
    }

    @Override
    public synchronized void onIndexed(IndexResult result) {
        try {
            if (connection == null) {
                Connection conn = factory.createConnection();
                conn.start();
                connection = conn;
            }
            try (Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
                 MessageProducer producer = session.createProducer(session.createTopic(Broker.INDEXED_TOPIC))) {
                producer.setDeliveryMode(DeliveryMode.PERSISTENT);
                producer.send(session.createTextMessage(Broker.GSON.toJson(BookIndexedEvent.of(result, null, workerId))));
            }
        } catch (JMSException e) {
            LOG.warn("BookIndexed for book {} was not published; Search refreshes its filters on the next event: {}",
                    result.bookId(), e.getMessage());
            close();
        }
    }

    /** Closes the connection, if it is open; a later publication opens a new one. */
    @Override
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (JMSException e) {
                LOG.debug("Error closing the broker connection", e);
            }
            connection = null;
        }
    }
}
