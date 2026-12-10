package com.thescratchers.searchengine.indexer.architecture.model;

import java.util.Objects;

/**
 * Identity of one committed change in Design A (documents/cluster.md, section 9.1).
 *
 * @param origin  the index origin that committed it, {@code <WORKER_ID>:<uuid>}
 * @param version its {@code index_version} within the origin (1, 2, 3, ...)
 */
public record IndexVersion(String origin, long version) {

    public IndexVersion {
        Objects.requireNonNull(origin, "origin");
    }
}
