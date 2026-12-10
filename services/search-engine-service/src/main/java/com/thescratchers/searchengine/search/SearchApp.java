package com.thescratchers.searchengine.search;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.ListenerConfig;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.common.infrastructure.ConsulRegistration;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.infrastructure.HealthEndpoints;
import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.RequestTracing;
import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.model.ReplicationState;
import com.thescratchers.searchengine.search.architecture.operations.FilterValuesCache;
import com.thescratchers.searchengine.search.architecture.operations.IndexReplicator;
import com.thescratchers.searchengine.search.architecture.operations.SearchService;
import com.thescratchers.searchengine.search.architecture.ports.IndexReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.broker.BookIndexedSubscriber;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteDatamartReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteIndexCopy;
import com.thescratchers.searchengine.search.infrastructure.adapters.hazelcast.HazelcastIndexReader;
import com.thescratchers.searchengine.search.infrastructure.adapters.peers.HttpPeerFeeds;
import com.thescratchers.searchengine.search.infrastructure.adapters.web.SearchController;
import io.javalin.Javalin;
import io.javalin.http.HandlerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Entry point and composition root of the Search Engine Service: the front-end API over the
 * index written by the Indexer Service. The only class that knows which adapter implements each
 * port.
 *
 * <p>Configuration: {@code SEARCH_PORT} (default 7003), {@code DATA_DIR} (the datamart is
 * {@code DATA_DIR/datamarts/datamart.db}, opened read-only) and {@code BROKER_URL} (subscription to
 * {@code BookIndexed} events). The service starts and answers requests even if the datamart or
 * the broker are not available yet; {@code GET /ready} tells whether it can answer searches. The
 * worker identity and {@code CONSUL_URL} of {@code documents/cluster.md} are also read.
 * {@code TASK_LOG_SEARCH=false} turns off the {@code task=search} log line (headers stay).
 *
 * <p>Design A (documents/cluster.md, section 9.1): when {@code INDEX_PEERS} is set and
 * {@code INDEX_BACKEND} is {@code sqlite}, the service reads its own complete copy,
 * {@code DATA_DIR/datamarts/search-copy.db}, which an {@link IndexReplicator} fills from the peers
 * every second and on every {@code BookIndexed} event, and serves the copy's change feed to its
 * peers. {@code INDEX_MAX_LAG_SECONDS} bounds the lag reported in the replication state. Without
 * {@code INDEX_PEERS} it reads the indexer's {@code datamart.db}, as in Stage 2.
 *
 * <p>Design B (section 9.2): with {@code INDEX_BACKEND=hazelcast} the service is a Hazelcast client
 * of the members listed in {@code HAZELCAST_MEMBERS}, which hold the index. It starts without
 * waiting for them and is ready once its client is connected.
 */
public final class SearchApp {

    /** Name reported by the health endpoint. */
    public static final String SERVICE_NAME = "search-engine-service";

    /** Name of the role in Consul and in {@code WORKER_ROLES}. */
    public static final String ROLE = "search";

    /** File of the Design A copy inside {@code DATA_DIR/datamarts}. */
    public static final String SEARCH_COPY_FILE = "search-copy.db";

    private static final Logger LOG = LoggerFactory.getLogger(SearchApp.class);

    private SearchApp() {
    }

    /** Starts the service wired from the configuration and stops it when the JVM shuts down. */
    public static void main(String[] args) throws StorageException {
        WorkerIdentity identity = WorkerIdentity.fromConfig();
        int port = Config.getInt("SEARCH_PORT", 7003);
        String brokerUrl = Config.get("BROKER_URL", "tcp://localhost:61616");
        String indexPeers = Config.get("INDEX_PEERS", "");
        Instance instance;
        if (!indexPeers.isBlank() && Config.get("INDEX_BACKEND", "sqlite").equalsIgnoreCase("sqlite")) {
            List<String> peers = IndexReplicator.peersExcept(indexPeers, identity.advertiseHost() + ":" + port);
            Duration maxLag = Duration.ofSeconds(Config.getInt("INDEX_MAX_LAG_SECONDS",
                    (int) IndexReplicator.DEFAULT_MAX_LAG.toSeconds()));
            instance = startCopy(port, Config.datamartsDir().resolve(SEARCH_COPY_FILE), peers, maxLag, brokerUrl,
                    identity);
        } else if (Config.get("INDEX_BACKEND", "sqlite").equalsIgnoreCase("hazelcast")) {
            instance = startHazelcast(port, HazelcastSettings.fromConfig(identity.advertiseHost()).asyncClientConfig(),
                    brokerUrl, identity);
        } else {
            instance = startOverDatamart(port, Config.datamartDb(), brokerUrl, identity);
        }
        ConsulRegistration consul = ConsulRegistration.fromConfig(ROLE, instance.app().port(), identity).start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            consul.close();
            instance.close();
        }, "search-shutdown"));
    }

    /**
     * Starts a search instance over the indexer's datamart, as in Stage 2, subscribed to
     * {@code BookIndexed} events at {@code brokerUrl}.
     */
    public static Instance startOverDatamart(int port, Path datamart, String brokerUrl, WorkerIdentity identity) {
        SqliteDatamartReader reader = new SqliteDatamartReader(datamart);
        FilterValuesCache filterValues = new FilterValuesCache(reader);
        BookIndexedSubscriber subscriber = new BookIndexedSubscriber(brokerUrl, filterValues);
        Javalin app = start(port, reader, filterValues, identity, readiness(reader));
        subscriber.start();
        return new Instance(app, subscriber, null, null);
    }

    /**
     * Starts a Design B search instance: a Hazelcast client of the cluster that holds the index. The
     * client connects in the background, so the instance answers {@code /health} at once; it is ready
     * (documents/cluster.md, section 6.2) while the client is connected to the cluster. The cluster
     * keeps serving reads while partitions migrate, so a migration does not make it unready.
     *
     * @param clientConfig see {@link HazelcastSettings#asyncClientConfig()}; a listener is added to it
     * @param brokerUrl    broker of the {@code BookIndexed} events, or {@code null} for none (tests)
     */
    public static Instance startHazelcast(int port, ClientConfig clientConfig, String brokerUrl,
                                          WorkerIdentity identity) {
        AtomicBoolean connected = new AtomicBoolean();
        clientConfig.addListenerConfig(new ListenerConfig((com.hazelcast.core.LifecycleListener) event -> {
            LifecycleEvent.LifecycleState state = event.getState();
            if (state == LifecycleEvent.LifecycleState.CLIENT_CONNECTED) {
                connected.set(true);
            } else if (state == LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED
                    || state == LifecycleEvent.LifecycleState.SHUTTING_DOWN
                    || state == LifecycleEvent.LifecycleState.SHUTDOWN) {
                connected.set(false);
            }
        }));
        HazelcastInstance client = HazelcastClient.newHazelcastClient(clientConfig);
        HazelcastIndexReader reader = new HazelcastIndexReader(client);
        FilterValuesCache filterValues = new FilterValuesCache(reader);
        BookIndexedSubscriber subscriber = brokerUrl == null ? null : new BookIndexedSubscriber(brokerUrl, filterValues);
        Javalin app = start(port, reader, filterValues, identity, () -> connected.get() ? Readiness.ok()
                : Readiness.notReady("Hazelcast client is not connected to the cluster"));
        if (subscriber != null) {
            subscriber.start();
        }
        return new Instance(app, subscriber, null, client);
    }

    /**
     * Starts a Design A search instance over its own copy at {@code copyDb}, which it creates if
     * needed and fills by pulling from {@code peers}.
     *
     * @param peers     {@code host:port} of the indexers and other search instances, without this one
     * @param maxLag    {@code INDEX_MAX_LAG_SECONDS}
     * @param brokerUrl broker of the {@code BookIndexed} events, or {@code null} to rely only on the
     *                  periodic pull (tests)
     * @throws StorageException if the copy cannot be created
     */
    public static Instance startCopy(int port, Path copyDb, List<String> peers, Duration maxLag, String brokerUrl,
                                     WorkerIdentity identity) throws StorageException {
        SqliteIndexCopy copy = new SqliteIndexCopy(copyDb);
        SqliteDatamartReader reader = new SqliteDatamartReader(copyDb);
        FilterValuesCache filterValues = new FilterValuesCache(reader);
        IndexReplicator replicator = new IndexReplicator(copy, new HttpPeerFeeds(), peers, filterValues, maxLag);
        BookIndexedSubscriber subscriber = brokerUrl == null ? null
                : new BookIndexedSubscriber(brokerUrl, filterValues, replicator::requestPull);
        Javalin app = start(port, reader, filterValues, identity,
                Readiness.Check.all(readiness(reader), copyReadiness(replicator::state)),
                new IndexSyncRoutes(copy.feed()));
        replicator.start();
        if (subscriber != null) {
            subscriber.start();
        }
        return new Instance(app, subscriber, replicator, null);
    }

    /**
     * Starts the HTTP server on {@code port} ({@code 0} picks a free port) over the datamart of
     * {@code DATA_DIR}, without subscribing to index events, and returns it running.
     */
    public static Javalin start(int port) {
        SqliteDatamartReader reader = new SqliteDatamartReader(Config.datamartDb());
        return start(port, reader, new FilterValuesCache(reader));
    }

    /** Starts the HTTP server on {@code port} over the given index and filter cache. */
    public static Javalin start(int port, IndexReader reader, FilterValuesCache filterValues) {
        return start(port, reader, filterValues, WorkerIdentity.fromConfig(), Readiness.Check.alwaysReady());
    }

    /** Starts the HTTP server on {@code port} ({@code 0} picks a free port) and returns it running. */
    public static Javalin start(int port, IndexReader reader, FilterValuesCache filterValues,
                                WorkerIdentity identity, Readiness.Check readiness) {
        return start(port, reader, filterValues, identity, readiness, null);
    }

    /**
     * Same as {@link #start(int, IndexReader, FilterValuesCache, WorkerIdentity, Readiness.Check)},
     * also serving {@code indexSync}, the Design A routes over the copy, unless it is {@code null}.
     */
    public static Javalin start(int port, IndexReader reader, FilterValuesCache filterValues,
                                WorkerIdentity identity, Readiness.Check readiness, IndexSyncRoutes indexSync) {
        Javalin app = Javalin.create(config -> {
            config.http.defaultContentType = "application/json";
            // Browser front-ends may be served from another origin (see documents/openapi.yaml).
            config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> rule.anyHost()));
        });
        if (Config.getBoolean("TASK_LOG_SEARCH", true)) {
            RequestTracing.install(app, identity, new RequestTracing.TaskRoute(HandlerType.GET, "/search", TaskLog.SEARCH));
        } else {
            // Benchmarks: keep the tracing headers, drop the one log line per search.
            RequestTracing.install(app, identity);
        }
        app.get("/health", ctx -> ctx.result(HealthEndpoints.health(SERVICE_NAME, identity)));
        app.get("/ready", ctx -> {
            HealthEndpoints.Response response = HealthEndpoints.ready(SERVICE_NAME, identity, readiness.check());
            ctx.status(response.status()).result(response.body());
        });
        new SearchController(new SearchService(reader, filterValues)).register(app);
        if (indexSync != null) {
            indexSync.register(app);
        }
        app.start(port);
        LOG.info("{} listening on port {}", SERVICE_NAME, app.port());
        return app;
    }

    /**
     * Readiness of a search instance (documents/cluster.md, section 6.2): its local index is present
     * and can be read. A Design A copy adds {@link #copyReadiness}.
     */
    public static Readiness.Check readiness(IndexReader reader) {
        return () -> {
            try {
                reader.findBook(0);
                return Readiness.ok();
            } catch (IndexUnavailableException e) {
                return Readiness.notReady("local index is not available yet");
            } catch (StorageException e) {
                return Readiness.notReady("local index cannot be read: " + e.getMessage());
            }
        };
    }

    /**
     * The version condition of a Design A copy (documents/cluster.md, section 9.1, "Readiness"): the
     * starting catch-up has finished, and no version seen on a reachable peer has waited for longer
     * than {@code INDEX_MAX_LAG_SECONDS}. A copy that is catching up is not in the gateway's pool.
     *
     * @param state the latest {@link ReplicationState} of the copy's replicator
     */
    public static Readiness.Check copyReadiness(Supplier<ReplicationState> state) {
        return () -> state.get().notReadyReason(Instant.now()).map(Readiness::notReady).orElseGet(Readiness::ok);
    }

    /**
     * A running search instance and the components it owns.
     *
     * @param app        the HTTP server
     * @param subscriber the {@code BookIndexed} subscription, or {@code null} if none
     * @param replicator the Design A pull of the copy, or {@code null} over the indexer's datamart;
     *                   its {@link IndexReplicator#state()} feeds {@code GET /ready}
     * @param hazelcast  the Design B client of the index, or {@code null} in Design A
     */
    public record Instance(Javalin app, BookIndexedSubscriber subscriber, IndexReplicator replicator,
                           HazelcastInstance hazelcast)
            implements AutoCloseable {

        /** Stops the subscription, then the pull, then the HTTP server, then the Hazelcast client. */
        @Override
        public void close() {
            if (subscriber != null) {
                subscriber.close();
            }
            if (replicator != null) {
                replicator.close();
            }
            app.stop();
            if (hazelcast != null) {
                hazelcast.shutdown();
            }
        }
    }
}
