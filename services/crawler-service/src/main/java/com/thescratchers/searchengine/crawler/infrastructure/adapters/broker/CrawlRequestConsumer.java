package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.model.IngestResult;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Takes books from the {@code crawl.requests} queue and ingests them (cluster contract, section 7.1).
 *
 * <ul>
 *   <li><b>Claim.</b> The queue hands each message to one consumer, with a prefetch of 1, so an idle
 *       crawler of any node can take the next book. Requests for the same book share a message group
 *       and are never handled by two crawlers at once.</li>
 *   <li><b>Acknowledgement.</b> Each worker thread uses a transacted session and commits it only
 *       after the book is stored, recorded and announced with {@code BookDownloaded}. A book that
 *       Gutenberg does not have is also acknowledged: retrying cannot succeed.</li>
 *   <li><b>Retry.</b> Any other failure (Gutenberg error, storage error, broker unavailable when
 *       announcing) rolls the session back, and a crawler that dies never commits: the broker then
 *       redelivers the message up to 5 times, and then moves it to {@code ActiveMQ.DLQ}. The
 *       message group keeps the retries on the same crawler while it is alive; another crawler
 *       takes the book only if that one dies. Ingesting is idempotent, so a retry never downloads a stored book
 *       again.</li>
 * </ul>
 *
 * <p>The connection uses the {@code failover:} transport, so the consumer starts even if the broker
 * is down and resumes when it returns.
 */
public final class CrawlRequestConsumer implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(CrawlRequestConsumer.class);
    private static final long RECEIVE_TIMEOUT_MS = 1000;

    private final ConnectionFactory factory;
    private final IngestionService ingestion;
    private final int workers;
    private final TaskLog taskLog;
    private final Thread connector;
    private final List<Thread> workerThreads = new ArrayList<>();
    private final AtomicInteger activeWorkers = new AtomicInteger();
    private volatile Connection connection;
    private volatile boolean closed;

    /**
     * @param brokerUrl broker URL ({@code BROKER_URL}); wrapped in {@code failover:(...)} if needed
     * @param ingestion ingestion use cases (thread-safe)
     * @param workers   consumer threads ({@code CRAWLER_WORKERS}), at least 1
     */
    public CrawlRequestConsumer(String brokerUrl, IngestionService ingestion, int workers) {
        this(brokerUrl, ingestion, workers, WorkerIdentity.fromConfig());
    }

    /** @param identity worker reported in the task log lines */
    public CrawlRequestConsumer(String brokerUrl, IngestionService ingestion, int workers, WorkerIdentity identity) {
        this(factoryFor(brokerUrl), ingestion, workers, identity);
    }

    /** Same as the public constructors, on a given connection factory (tests). */
    CrawlRequestConsumer(ConnectionFactory factory, IngestionService ingestion, int workers, WorkerIdentity identity) {
        if (workers < 1) {
            throw new IllegalArgumentException("CRAWLER_WORKERS must be at least 1 but was " + workers);
        }
        this.factory = factory;
        this.ingestion = ingestion;
        this.workers = workers;
        this.taskLog = new TaskLog(identity);
        this.connector = new Thread(this::connect, "crawl-consumer-connector");
        this.connector.setDaemon(true);
    }

    /** Starts connecting in the background and then the workers; it returns immediately. */
    public void start() {
        connector.start();
    }

    private void connect() {
        try {
            Connection conn = factory.createConnection();
            connection = conn;
            if (closed) {
                conn.close();
                return;
            }
            conn.start();
            for (int i = 1; i <= workers; i++) {
                Thread worker = new Thread(() -> work(conn), "crawl-worker-" + i);
                worker.setDaemon(true);
                workerThreads.add(worker);
                worker.start();
            }
            LOG.info("Consuming queue {} with {} worker(s)", CrawlMessages.QUEUE, workers);
        } catch (JMSException e) {
            if (!closed) {
                LOG.error("Cannot connect to the broker; crawl requests will not be consumed", e);
            }
        }
    }

    /**
     * Takes requests until the consumer is closed. A broker error (a failed commit or rollback, a
     * broken session) never ends the worker: it opens a new session and goes on. The uncommitted
     * request goes back to the queue with the old session.
     */
    private void work(Connection conn) {
        while (!closed) {
            try (Session session = conn.createSession(true, Session.SESSION_TRANSACTED);
                 MessageConsumer consumer = session.createConsumer(session.createQueue(CrawlMessages.QUEUE))) {
                activeWorkers.incrementAndGet();
                try {
                    while (!closed) {
                        Message message = consumer.receive(RECEIVE_TIMEOUT_MS);
                        if (message != null) {
                            handle(session, message);
                        }
                    }
                } finally {
                    activeWorkers.decrementAndGet();
                }
            } catch (JMSException | RuntimeException e) {
                if (closed) {
                    return;
                }
                LOG.warn("Worker {} lost its session ({}); opening a new one", Thread.currentThread().getName(),
                        e.getMessage());
                pause();
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(RECEIVE_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Whether every worker has an open session on the queue, for the crawler's readiness
     * ({@code GET /ready}). It is false before the connection opens, while a worker replaces a
     * broken session and after {@link #close()}.
     */
    public boolean isConsuming() {
        return !closed && activeWorkers.get() == workers;
    }

    private void handle(Session session, Message message) throws JMSException {
        long started = System.nanoTime();
        CrawlRequest request = null;
        try {
            request = parse(message);
            IngestResult result = ingestion.ingest(request.bookId(), request.taskId());
            session.commit();
            boolean duplicate = IngestResult.STATUS_ALREADY_AVAILABLE.equals(result.status());
            completed(request, duplicate ? TaskLog.DUPLICATE : TaskLog.OK, started);
        } catch (DownloadException e) {
            if (e.reason() == DownloadException.Reason.NOT_FOUND) {
                session.commit();
                LOG.info("Book {} does not exist on Project Gutenberg; crawl task dropped", request.bookId());
                completed(request, TaskLog.FAILED, started);
            } else {
                retry(session, message, request, e, started);
            }
        } catch (Exception e) {
            retry(session, message, request, e, started);
        }
    }

    private void retry(Session session, Message message, CrawlRequest request, Exception cause, long started)
            throws JMSException {
        LOG.warn("Crawl task {} failed (delivery {}); it goes back to the queue: {}",
                request == null ? message.getJMSMessageID() : request.taskId(), deliveryCount(message),
                cause.getMessage());
        session.rollback();
        if (request != null) {
            completed(request, TaskLog.FAILED, started);
        }
    }

    private void completed(CrawlRequest request, String outcome, long started) {
        taskLog.completed(TaskLog.INGEST, request.taskId(), request.bookId(), outcome, (System.nanoTime() - started) / 1_000_000);
    }

    private static CrawlRequest parse(Message message) throws JMSException {
        if (!(message instanceof TextMessage text)) {
            throw new IllegalArgumentException("expected a text message but got " + message.getClass().getSimpleName());
        }
        return CrawlMessages.fromJson(text.getText());
    }

    private static int deliveryCount(Message message) {
        try {
            return message.propertyExists("JMSXDeliveryCount") ? message.getIntProperty("JMSXDeliveryCount") : 1;
        } catch (JMSException e) {
            return 1;
        }
    }

    /** Connection factory for {@code brokerUrl}: failover transport, prefetch 1, no client redelivery. */
    static ActiveMQConnectionFactory factoryFor(String brokerUrl) {
        ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(failoverUrl(brokerUrl));
        factory.getRedeliveryPolicy().setMaximumRedeliveries(0);
        factory.getPrefetchPolicy().setQueuePrefetch(1);
        return factory;
    }

    /** Wraps {@code brokerUrl} in the {@code failover:} transport unless it already uses it. */
    static String failoverUrl(String brokerUrl) {
        if (brokerUrl.startsWith("failover:")) {
            return brokerUrl;
        }
        return "failover:(" + brokerUrl + ")?initialReconnectDelay=1000&maxReconnectDelay=10000";
    }

    /** Stops the workers after their current book and closes the connection. */
    @Override
    public void close() {
        closed = true;
        Connection conn = connection;
        if (conn == null) {
            connector.interrupt();
            return;
        }
        for (Thread worker : workerThreads) {
            try {
                worker.join(RECEIVE_TIMEOUT_MS * 2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            conn.close();
        } catch (JMSException e) {
            LOG.warn("Error closing the broker connection", e);
        }
    }
}
