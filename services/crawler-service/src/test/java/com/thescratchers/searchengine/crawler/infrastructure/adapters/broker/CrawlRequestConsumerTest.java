package com.thescratchers.searchengine.crawler.infrastructure.adapters.broker;

import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.SampleBooks;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.CrawlScheduler;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg.GutenbergHttpClient;
import io.javalin.Javalin;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSException;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs crawlers on the crawl work queue of a real, non-persistent ActiveMQ broker. */
class CrawlRequestConsumerTest {

    private static final long WAIT_MS = 30_000;
    private static final int MISSING = 404;
    private static final int BROKEN = 5;
    private static final int SLOW = 98;
    private static final List<Integer> CORPUS = List.of(11, 84, 1342, 2701);

    @TempDir
    Path tempDir;

    private final Map<Integer, AtomicInteger> downloads = new ConcurrentHashMap<>();
    private final CountDownLatch slowStarted = new CountDownLatch(1);
    private final CountDownLatch releaseSlow = new CountDownLatch(1);
    private final List<AutoCloseable> resources = new ArrayList<>();
    private Javalin gutenberg;
    private CrawlTestBroker broker;
    private ActiveMqCrawlQueue queue;
    private CrawlScheduler scheduler;

    @BeforeEach
    void setUp() throws Exception {
        gutenberg = Javalin.create().get("/cache/epub/{id}/{file}", ctx -> {
            int id = Integer.parseInt(ctx.pathParam("id"));
            int attempt = downloads.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            if (id == MISSING) {
                ctx.status(404);
            } else if (id == BROKEN) {
                ctx.status(500);
            } else {
                if (id == SLOW && attempt == 1) {
                    slowStarted.countDown();
                    releaseSlow.await(WAIT_MS, TimeUnit.MILLISECONDS);
                }
                ctx.result(SampleBooks.rawText(id));
            }
        }).start(0);
        broker = new CrawlTestBroker(tempDir.resolve("broker"));
        queue = new ActiveMqCrawlQueue(new ActiveMQConnectionFactory(broker.url()));
        scheduler = new CrawlScheduler(queue);
    }

    @AfterEach
    void tearDown() throws Exception {
        releaseSlow.countDown();
        for (int i = resources.size() - 1; i >= 0; i--) {
            resources.get(i).close();
        }
        queue.close();
        broker.close();
        gutenberg.stop();
    }

    @Test
    void rejectsLessThanOneWorker() {
        assertThrows(IllegalArgumentException.class, () -> new CrawlRequestConsumer(broker.url(), crawler("n1"), 0));
    }

    @Test
    void wrapsTheBrokerUrlInTheFailoverTransport() {
        assertEquals("failover:(tcp://a:1)?initialReconnectDelay=1000&maxReconnectDelay=10000",
                CrawlRequestConsumer.failoverUrl("tcp://a:1"));
        assertEquals("failover:(tcp://a:1,tcp://b:2)", CrawlRequestConsumer.failoverUrl("failover:(tcp://a:1,tcp://b:2)"));
    }

    @Test
    void aQueuedBookIsStoredAndAnnounced() throws Exception {
        SqliteIngestionLog log = new SqliteIngestionLog(tempDir.resolve("n1/datalake/ingestion.db"));
        start(crawler("n1", log), 1);

        CrawlRequest request = scheduler.schedule(1342);

        TextMessage announced = (TextMessage) broker.receive(CrawlTestBroker.DOWNLOADED_QUEUE, WAIT_MS);
        assertNotNull(announced);
        assertTrue(announced.getText().contains("\"book_id\":1342"));
        assertTrue(announced.getText().contains("\"task_id\":\"" + request.taskId() + "\""));
        assertTrue(announced.getText().contains("\"worker_id\":\"n1-w1\""));
        assertTrue(log.findById(1342).orElseThrow().isAvailable());
        assertEquals(36, request.taskId().length());
    }

    @Test
    void crawlersOfTwoNodesShareTheQueueAndDownloadEveryBookOnce() throws Exception {
        start(crawler("n1"), 2);
        start(crawler("n2"), 2);

        for (int bookId : CORPUS) {
            scheduler.schedule(bookId);
            scheduler.schedule(bookId);
        }

        try (MessageConsumer announced = broker.consumer(CrawlTestBroker.DOWNLOADED_QUEUE)) {
            for (int i = 0; i < CORPUS.size() * 2; i++) {
                assertNotNull(announced.receive(WAIT_MS), "BookDownloaded " + (i + 1));
            }
        }
        for (int bookId : CORPUS) {
            assertEquals(1, downloads.get(bookId).get(), "downloads of book " + bookId);
        }
    }

    @Test
    void aFailingBookIsRetriedFiveTimesAndThenGoesToTheDeadLetterQueue() throws Exception {
        start(crawler("n1"), 1);

        scheduler.schedule(BROKEN);

        TextMessage dead = (TextMessage) broker.receive(CrawlTestBroker.DLQ, WAIT_MS);
        assertNotNull(dead);
        assertTrue(dead.getText().contains("\"book_id\":" + BROKEN));
        assertEquals(6, downloads.get(BROKEN).get());
    }

    @Test
    void aBookThatDoesNotExistIsNotRetried() throws Exception {
        start(crawler("n1"), 1);

        scheduler.schedule(MISSING);
        scheduler.schedule(11);

        assertNotNull(broker.receive(CrawlTestBroker.DOWNLOADED_QUEUE, WAIT_MS));
        assertNull(broker.receive(CrawlTestBroker.DLQ, 3000));
        assertEquals(1, downloads.get(MISSING).get());
    }

    @Test
    void aBookClaimedByACrawlerThatStopsIsTakenByAnother() throws Exception {
        CrawlRequestConsumer first = start(crawler("n1"), 1);
        scheduler.schedule(SLOW);
        assertTrue(slowStarted.await(WAIT_MS, TimeUnit.MILLISECONDS));

        SqliteIngestionLog survivorLog = new SqliteIngestionLog(tempDir.resolve("n2/datalake/ingestion.db"));
        start(crawler("n2", survivorLog), 1);
        first.close();

        TextMessage announced = (TextMessage) broker.receive(CrawlTestBroker.DOWNLOADED_QUEUE, WAIT_MS);
        assertNotNull(announced);
        assertTrue(announced.getText().contains("\"book_id\":" + SLOW));
        assertTrue(survivorLog.findById(SLOW).orElseThrow().isAvailable());
    }

    @Test
    void aWorkerWhoseCommitFailsKeepsTakingRequests() throws Exception {
        AtomicInteger failedCommits = new AtomicInteger();
        CrawlRequestConsumer consumer = new CrawlRequestConsumer(
                failingFirstCommit(CrawlRequestConsumer.factoryFor(broker.url()), failedCommits), crawler("n1"), 1,
                new WorkerIdentity("n1", "n1-w1", "127.0.0.1"));
        resources.add(consumer);
        consumer.start();

        scheduler.schedule(1342);
        scheduler.schedule(84);

        Set<String> announced = new HashSet<>();
        for (int i = 0; i < 10 && announced.size() < 2; i++) {
            TextMessage message = (TextMessage) broker.receive(CrawlTestBroker.DOWNLOADED_QUEUE, WAIT_MS);
            assertNotNull(message, "BookDownloaded after " + announced);
            announced.add(message.getText().contains("\"book_id\":1342") ? "1342" : "84");
        }
        assertEquals(Set.of("1342", "84"), announced);
        assertEquals(1, failedCommits.get());
        for (int i = 0; i < 50 && !consumer.isConsuming(); i++) {
            Thread.sleep(100);
        }
        assertTrue(consumer.isConsuming());
    }

    @Test
    void isNotConsumingOnceClosed() throws Exception {
        CrawlRequestConsumer consumer = start(crawler("n1"), 2);
        for (int i = 0; i < 50 && !consumer.isConsuming(); i++) {
            Thread.sleep(100);
        }
        assertTrue(consumer.isConsuming());

        consumer.close();

        assertFalse(consumer.isConsuming());
    }

    /**
     * A factory whose first {@code Session.commit()} breaks the session (closes it) and fails, as a
     * commit does when the broker connection drops at that moment.
     */
    private static ConnectionFactory failingFirstCommit(ConnectionFactory real, AtomicInteger failedCommits) {
        return proxy(ConnectionFactory.class, real, (method, result) ->
                result instanceof Connection connection ? proxy(Connection.class, connection, (m, r) ->
                        r instanceof Session session ? proxy(Session.class, session, null, failedCommits) : r, null) : result,
                null);
    }

    private static <T> T proxy(Class<T> type, T target, BiFunction<Method, Object, Object> wrapResult,
                               AtomicInteger failedCommits) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, method, args) -> {
            if (failedCommits != null && method.getName().equals("commit") && failedCommits.get() == 0) {
                failedCommits.incrementAndGet();
                ((Session) target).close();
                throw new JMSException("commit failed: connection dropped (test)");
            }
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            return wrapResult == null ? result : wrapResult.apply(method, result);
        }));
    }

    private CrawlRequestConsumer start(IngestionService crawler, int workers) {
        CrawlRequestConsumer consumer = new CrawlRequestConsumer(broker.url(), crawler, workers);
        resources.add(consumer);
        consumer.start();
        return consumer;
    }

    private IngestionService crawler(String node) throws Exception {
        return crawler(node, new SqliteIngestionLog(tempDir.resolve(node + "/datalake/ingestion.db")));
    }

    /** The crawler of one node: its own datalake and ingestion log, the shared broker and Gutenberg. */
    private IngestionService crawler(String node, SqliteIngestionLog log) {
        GutenbergHttpClient client = new GutenbergHttpClient("http://localhost:" + gutenberg.port(), Duration.ofSeconds(WAIT_MS / 1000));
        FileSystemDatalake datalake = new FileSystemDatalake(tempDir.resolve(node + "/datalake"), DatalakeLayout.TIME_BASED);
        ActiveMqBookDownloadedPublisher publisher = new ActiveMqBookDownloadedPublisher(new ActiveMQConnectionFactory(broker.url()), node + "-w1");
        resources.add(publisher);
        return new IngestionService(new BookDownloader(client, datalake, Clock.systemUTC()), log, publisher);
    }
}
