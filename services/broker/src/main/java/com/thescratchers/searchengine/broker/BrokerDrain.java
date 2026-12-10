package com.thescratchers.searchengine.broker;

import jakarta.jms.Connection;
import jakarta.jms.DeliveryMode;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;

import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Moves the messages left on one broker to the other (documents/cluster.md, section 7.5).
 *
 * <p>The two brokers are independent. While {@code n1} is down every client works on {@code n2};
 * when {@code n1} returns, the clients go back to it and the messages still queued on {@code n2}
 * have no consumer. This tool takes each of them from {@code from} and sends it to {@code to}, one
 * at a time: it commits on {@code to} first and then on {@code from}, so a message is never lost. If
 * the tool stops between both commits, that message is sent twice, which is harmless because
 * ingesting and indexing a book are idempotent. The text, {@code JMSXGroupID} and the other
 * application properties are kept. A queue is done when it stays empty for one second.
 *
 * <p>Usage, from the broker container of the node to drain:
 * {@code java -cp /app/broker.jar com.thescratchers.searchengine.broker.BrokerDrain tcp://localhost:61616 tcp://n1:61616}
 * [queue ...] (default {@code crawl.requests books.downloaded}).
 */
public final class BrokerDrain {

    /** Queues drained when none is given. {@code books.indexed} is a topic: it keeps nothing. */
    public static final List<String> DEFAULT_QUEUES = List.of("crawl.requests", "books.downloaded");

    private static final long EMPTY_WAIT_MS = 1000;
    private static final String GROUP_ID = "JMSXGroupID";

    private BrokerDrain() {
    }

    public static void main(String[] args) throws JMSException {
        if (args.length < 2) {
            System.err.println("Usage: BrokerDrain <from broker url> <to broker url> [queue ...]");
            System.exit(2);
        }
        List<String> queues = args.length > 2 ? List.of(args).subList(2, args.length) : DEFAULT_QUEUES;
        Map<String, Integer> moved = drain(args[0], args[1], queues);
        moved.forEach((queue, count) -> System.out.println(queue + ": " + count + " messages moved"));
    }

    /**
     * Moves every message of {@code queues} from {@code fromUrl} to {@code toUrl}.
     *
     * @return messages moved per queue, in the order given
     * @throws JMSException if a broker cannot be reached; the messages moved so far stay moved
     */
    public static Map<String, Integer> drain(String fromUrl, String toUrl, List<String> queues) throws JMSException {
        Map<String, Integer> moved = new LinkedHashMap<>();
        try (Connection from = new ActiveMQConnectionFactory(fromUrl).createConnection();
             Connection to = new ActiveMQConnectionFactory(toUrl).createConnection()) {
            from.start();
            for (String queue : queues) {
                moved.put(queue, drainQueue(from, to, queue));
            }
        }
        return moved;
    }

    private static int drainQueue(Connection from, Connection to, String queue) throws JMSException {
        int count = 0;
        try (Session in = from.createSession(true, Session.SESSION_TRANSACTED);
             Session out = to.createSession(true, Session.SESSION_TRANSACTED);
             MessageConsumer consumer = in.createConsumer(in.createQueue(queue));
             MessageProducer producer = out.createProducer(out.createQueue(queue))) {
            producer.setDeliveryMode(DeliveryMode.PERSISTENT);
            Message message;
            while ((message = consumer.receive(EMPTY_WAIT_MS)) != null) {
                producer.send(copy(message, out));
                out.commit();
                in.commit();
                count++;
            }
        }
        return count;
    }

    /** A new message of {@code session} with the text, group and application properties of {@code message}. */
    private static Message copy(Message message, Session session) throws JMSException {
        if (!(message instanceof TextMessage text)) {
            throw new JMSException("only text messages are used by the services, found "
                    + message.getClass().getSimpleName());
        }
        TextMessage copy = session.createTextMessage(text.getText());
        Enumeration<?> names = message.getPropertyNames();
        while (names.hasMoreElements()) {
            String name = (String) names.nextElement();
            if (!name.startsWith("JMSX")) {
                copy.setObjectProperty(name, message.getObjectProperty(name));
            }
        }
        String group = message.getStringProperty(GROUP_ID);
        if (group != null) {
            copy.setStringProperty(GROUP_ID, group);
        }
        return copy;
    }
}
