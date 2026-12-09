package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import jakarta.jms.Connection;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.RedeliveryPolicy;
import org.apache.activemq.broker.BrokerPlugin;
import org.apache.activemq.broker.BrokerService;
import org.apache.activemq.broker.TransportConnector;
import org.apache.activemq.broker.region.policy.RedeliveryPolicyMap;
import org.apache.activemq.broker.util.RedeliveryPlugin;

import java.nio.file.Path;

/**
 * Non-persistent ActiveMQ broker for tests, on a free local port, with the redelivery policy of the
 * project's broker (5 broker-side redeliveries, then {@code ActiveMQ.DLQ}) and shorter delays.
 */
final class CrawlTestBroker implements AutoCloseable {

    static final String DLQ = "ActiveMQ.DLQ";
    static final String DOWNLOADED_QUEUE = ActiveMqBookDownloadedPublisher.QUEUE_NAME;

    private final BrokerService broker;
    private final String url;
    private final Connection client;
    private final Session session;

    CrawlTestBroker(Path dataDir) throws Exception {
        broker = new BrokerService();
        broker.setBrokerName("crawl-test-broker");
        broker.setPersistent(false);
        broker.setUseJmx(false);
        broker.setSchedulerSupport(true);
        broker.setDataDirectoryFile(dataDir.toFile());
        broker.setTmpDataDirectory(dataDir.resolve("tmp").toFile());

        // RedeliveryPlugin rejects delays of 1000 ms or less.
        RedeliveryPolicy policy = new RedeliveryPolicy();
        policy.setMaximumRedeliveries(5);
        policy.setInitialRedeliveryDelay(1100);
        policy.setRedeliveryDelay(1100);
        RedeliveryPolicyMap policies = new RedeliveryPolicyMap();
        policies.setDefaultEntry(policy);
        RedeliveryPlugin redelivery = new RedeliveryPlugin();
        redelivery.setRedeliveryPolicyMap(policies);
        broker.setPlugins(new BrokerPlugin[] {redelivery});

        TransportConnector connector = broker.addConnector("tcp://localhost:0");
        broker.start();
        broker.waitUntilStarted();
        url = connector.getPublishableConnectString();

        client = new ActiveMQConnectionFactory(url).createConnection();
        client.start();
        session = client.createSession(false, Session.AUTO_ACKNOWLEDGE);
    }

    String url() {
        return url;
    }

    /** Opens a consumer on {@code queue}; the caller closes it. */
    MessageConsumer consumer(String queue) throws Exception {
        return session.createConsumer(session.createQueue(queue));
    }

    /** Receives one message of {@code queue}, or {@code null} after {@code timeoutMs}. */
    Message receive(String queue, long timeoutMs) throws Exception {
        try (MessageConsumer consumer = consumer(queue)) {
            return consumer.receive(timeoutMs);
        }
    }

    @Override
    public void close() throws Exception {
        client.close();
        broker.stop();
        broker.waitUntilStopped();
    }
}
