package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.ports.CrawlQueue;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.DeliveryMode;
import jakarta.jms.JMSException;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;

import java.util.Objects;

/**
 * {@link CrawlQueue} adapter on the ActiveMQ queue {@code crawl.requests}. Messages are persistent
 * and grouped by book ({@code JMSXGroupID}), so two requests for the same book are never handled by
 * two crawlers at the same time. Thread-safe; the connection is opened lazily and reopened after a
 * failure.
 */
public final class ActiveMqCrawlQueue implements CrawlQueue, AutoCloseable {

    private final ConnectionFactory connectionFactory;
    private Connection connection;

    public ActiveMqCrawlQueue(ConnectionFactory connectionFactory) {
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
    }

    public static ActiveMqCrawlQueue fromConfig() {
        return new ActiveMqCrawlQueue(new ActiveMQConnectionFactory(Config.get("BROKER_URL", "tcp://localhost:61616")));
    }

    @Override
    public void submit(CrawlRequest request) throws EventPublicationException {
        try (Session session = connection().createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(CrawlMessages.QUEUE))) {
            producer.setDeliveryMode(DeliveryMode.PERSISTENT);
            TextMessage message = session.createTextMessage(CrawlMessages.toJson(request));
            message.setStringProperty("JMSXGroupID", CrawlMessages.groupOf(request.bookId()));
            producer.send(message);
        } catch (JMSException e) {
            close();
            throw new EventPublicationException("Broker unavailable while queueing book " + request.bookId(), e);
        }
    }

    private synchronized Connection connection() throws JMSException {
        if (connection == null) {
            connection = connectionFactory.createConnection();
            connection.start();
        }
        return connection;
    }

    @Override
    public synchronized void close() {
        if (connection != null) {
            try {
                connection.close();
            } catch (JMSException ignored) {
                // the connection is dropped anyway
            }
            connection = null;
        }
    }
}
