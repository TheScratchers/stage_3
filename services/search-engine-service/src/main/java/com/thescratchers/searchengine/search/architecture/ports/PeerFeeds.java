package com.thescratchers.searchengine.search.architecture.ports;

import com.thescratchers.searchengine.common.model.ChangePage;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

/**
 * The Design A change feeds served by the peers of a search copy, indexers and other copies alike
 * ({@code GET /index/versions} and {@code GET /index/changes}, documents/cluster.md, section 9.1).
 * A peer is addressed as {@code host:port}. A peer that is down or answers badly is an
 * {@link IOException}: the replicator skips it and tries again on the next round.
 */
public interface PeerFeeds {

    /** Returns the version {@code peer} holds for each origin. */
    Map<String, Long> versions(String peer) throws IOException;

    /**
     * Returns the next page of changes of {@code origin} after version {@code after}, or empty if
     * {@code peer} does not hold that origin.
     */
    Optional<ChangePage> changes(String peer, String origin, long after, int limit) throws IOException;
}
