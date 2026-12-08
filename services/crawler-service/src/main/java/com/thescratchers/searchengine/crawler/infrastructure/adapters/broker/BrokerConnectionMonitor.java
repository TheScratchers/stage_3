package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import org.apache.activemq.ActiveMQConnection;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.transport.TransportListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.jms.JMSException;
import java.io.IOException;

/**
 * Keeps one idle connection to the broker to tell whether it is reachable, for the crawler's
 * readiness ({@code GET /ready}, documents/cluster.md section 6.2).
 *
 * <p>The publisher only connects when it sends an event, so it cannot answer that question. This
 * connection uses the {@code failover:} transport: it connects in the background, follows the
 * clients to the failover broker and back, and reports every interruption and recovery.
 */
public final class BrokerConnectionMonitor implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(BrokerConnectionMonitor.class);

    private final ActiveMQConnectionFactory factory;
    private final Thread connector;
    private volatile ActiveMQConnection connection;
    private volatile boolean connected;
    private volatile boolean closed;

    /** @param brokerUrl broker URL; it is wrapped in {@code failover:(...)} unless it already uses it */
    public BrokerConnectionMonitor(String brokerUrl) {
        this.factory = new ActiveMQConnectionFactory(failoverUrl(brokerUrl));
        this.connector = new Thread(this::connect, "broker-connection-monitor");
        this.connector.setDaemon(true);
    }

    static String failoverUrl(String brokerUrl) {
        if (brokerUrl.startsWith("failover:")) {
            return brokerUrl;
        }
        return "failover:(" + brokerUrl + ")?initialReconnectDelay=1000&maxReconnectDelay=10000";
    }

    /** Starts connecting in the background; it returns immediately even if the broker is down. */
    public BrokerConnectionMonitor start() {
        connector.start();
        return this;
    }

    /** Whether the connection to a broker is open right now. */
    public boolean isConnected() {
        return connected && !closed;
    }

    private void connect() {
        try {
            ActiveMQConnection conn = (ActiveMQConnection) factory.createConnection();
            connection = conn;
            if (closed) {
                conn.close();
                return;
            }
            conn.addTransportListener(new StateListener());
            conn.start(); // blocks until a broker is reachable (failover transport)
            connected = true;
        } catch (JMSException e) {
            if (!closed) {
                LOG.error("Cannot open the broker connection used for readiness", e);
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        connected = false;
        ActiveMQConnection conn = connection;
        if (conn == null) {
            connector.interrupt();
            return;
        }
        try {
            conn.close();
        } catch (JMSException e) {
            LOG.warn("Error closing the broker connection used for readiness", e);
        }
    }

    private final class StateListener implements TransportListener {

        @Override
        public void onCommand(Object command) {
        }

        @Override
        public void onException(IOException error) {
            connected = false;
        }

        @Override
        public void transportInterupted() {
            connected = false;
        }

        @Override
        public void transportResumed() {
            connected = true;
        }
    }
}
