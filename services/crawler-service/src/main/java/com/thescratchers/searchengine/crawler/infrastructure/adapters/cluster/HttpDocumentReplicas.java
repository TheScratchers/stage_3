package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;
import com.thescratchers.searchengine.crawler.architecture.ports.DocumentReplicas;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@link DocumentReplicas} over HTTP (documents/cluster.md, section 7.2): sends the book with
 * {@code PUT /documents/{book_id}} to the crawlers of other nodes, found in Consul, until
 * {@code DATALAKE_REPLICAS} nodes hold it.
 *
 * <p>One replica per node, so losing a computer never loses every copy. The nodes are tried in an
 * order that depends on the book (highest random weight), so the books spread over every node and
 * the same book always prefers the same nodes. A node that does not answer is skipped for the next
 * one. With {@code DATALAKE_REPLICAS = 1} nothing is sent and Consul is not used.
 */
public final class HttpDocumentReplicas implements DocumentReplicas {

    /** Setting with the number of nodes that must hold a book before it is announced. */
    public static final String REPLICAS_KEY = "DATALAKE_REPLICAS";

    private static final Logger LOG = LoggerFactory.getLogger(HttpDocumentReplicas.class);

    private final ConsulCatalog catalog;
    private final DocumentsClient client;
    private final WorkerIdentity identity;
    private final String selfLocation;
    private final int replicas;

    /**
     * @param selfLocation {@code host:port} of this crawler
     * @param replicas     nodes that must hold a book, this one included (at least 1)
     */
    public HttpDocumentReplicas(ConsulCatalog catalog, DocumentsClient client, WorkerIdentity identity,
                                String selfLocation, int replicas) {
        if (replicas < 1) {
            throw new IllegalArgumentException(REPLICAS_KEY + " must be at least 1 but was " + replicas);
        }
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.client = Objects.requireNonNull(client, "client");
        this.identity = Objects.requireNonNull(identity, "identity");
        this.selfLocation = Objects.requireNonNull(selfLocation, "selfLocation");
        this.replicas = replicas;
    }

    @Override
    public List<String> replicate(StoredBook stored) throws ReplicationException {
        List<String> holders = new ArrayList<>(List.of(selfLocation));
        if (replicas == 1) {
            return holders;
        }
        int bookId = stored.bookId();
        DocumentsClient.Replica replica;
        try {
            replica = new DocumentsClient.Replica(
                    Files.readString(stored.headerFile(), StandardCharsets.UTF_8),
                    Files.readString(stored.bodyFile(), StandardCharsets.UTF_8),
                    stored.ingestedAt().toString(), null);
        } catch (IOException e) {
            throw new ReplicationException("Cannot read book " + bookId + " to replicate it: " + e.getMessage());
        }
        for (List<ConsulCatalog.Instance> node : otherNodes(bookId)) {
            if (holders.size() == replicas) {
                break;
            }
            for (ConsulCatalog.Instance peer : node) {
                if (store(peer, bookId, replica)) {
                    holders.add(peer.location());
                    break;
                }
            }
        }
        if (holders.size() < replicas) {
            throw new ReplicationException("Book " + bookId + " is held by " + holders.size() + " of "
                    + replicas + " nodes: not enough crawlers of other nodes are reachable");
        }
        return List.copyOf(holders);
    }

    private boolean store(ConsulCatalog.Instance peer, int bookId, DocumentsClient.Replica replica) {
        try {
            client.store(peer.location(), bookId,
                    new DocumentsClient.Replica(replica.header(), replica.body(), replica.ingestedAt(),
                            List.of(selfLocation, peer.location())));
            return true;
        } catch (IOException e) {
            LOG.warn("Cannot store a replica of book {} on {} ({}): {}", bookId, peer.workerId(), peer.location(),
                    e.getMessage());
            return false;
        }
    }

    /** The passing crawlers of the other nodes, grouped by node, in the preferred order for {@code bookId}. */
    private List<List<ConsulCatalog.Instance>> otherNodes(int bookId) {
        Map<String, List<ConsulCatalog.Instance>> byNode = new LinkedHashMap<>();
        for (ConsulCatalog.Instance instance : catalog.passing("crawler")) {
            if (!instance.node().equals(identity.nodeName())) {
                byNode.computeIfAbsent(instance.node(), node -> new ArrayList<>()).add(instance);
            }
        }
        return byNode.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, List<ConsulCatalog.Instance>> e) ->
                        weight(e.getKey(), bookId)).reversed())
                .map(Map.Entry::getValue)
                .toList();
    }

    /** Highest-random-weight score of {@code node} for {@code bookId}. */
    static long weight(String node, int bookId) {
        long h = node.hashCode() * 0x9E3779B97F4A7C15L + bookId;
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        return h ^ (h >>> 33);
    }
}
