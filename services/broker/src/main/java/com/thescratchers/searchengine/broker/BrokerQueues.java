package com.thescratchers.searchengine.broker;

import jakarta.jms.Connection;
import jakarta.jms.JMSException;
import jakarta.jms.QueueBrowser;
import jakarta.jms.Session;
import org.apache.activemq.ActiveMQConnectionFactory;

import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Counts the messages waiting in the queues of one broker without taking them, for the integrity
 * check after a fault (statement section 5.3): work still queued has not been done yet, and a
 * message in {@code ActiveMQ.DLQ} is work that was given up after its retries.
 *
 * <p>Usage: {@code java -cp services/broker/target/broker.jar com.thescratchers.searchengine.broker.BrokerQueues
 * tcp://n1:61616 [queue ...]} (default {@code crawl.requests books.downloaded ActiveMQ.DLQ}). Prints
 * {@code queue,messages} lines.
 */
public final class BrokerQueues {

    /** Queues counted when none is given. */
    public static final List<String> DEFAULT_QUEUES = List.of("crawl.requests", "books.downloaded", "ActiveMQ.DLQ");

    private BrokerQueues() {
    }

    public static void main(String[] args) throws JMSException {
        if (args.length < 1) {
            System.err.println("Usage: BrokerQueues <broker url> [queue ...]");
            System.exit(2);
        }
        List<String> queues = args.length > 1 ? List.of(args).subList(1, args.length) : DEFAULT_QUEUES;
        depth(args[0], queues).forEach((queue, count) -> System.out.println(queue + "," + count));
    }

    /**
     * Messages waiting in each of {@code queues}, in the order given.
     *
     * @throws JMSException if the broker cannot be reached
     */
    public static Map<String, Integer> depth(String url, List<String> queues) throws JMSException {
        Map<String, Integer> depth = new LinkedHashMap<>();
        try (Connection connection = new ActiveMQConnectionFactory(url).createConnection();
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
            connection.start();
            for (String queue : queues) {
                try (QueueBrowser browser = session.createBrowser(session.createQueue(queue))) {
                    int count = 0;
                    for (Enumeration<?> messages = browser.getEnumeration(); messages.hasMoreElements(); ) {
                        messages.nextElement();
                        count++;
                    }
                    depth.put(queue, count);
                }
            }
        }
        return depth;
    }
}
