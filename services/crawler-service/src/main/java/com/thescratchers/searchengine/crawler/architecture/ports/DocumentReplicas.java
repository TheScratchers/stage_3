package com.thescratchers.searchengine.crawler.architecture.ports;

import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;

import java.util.List;

/**
 * Copies a book stored on this node to other nodes, so that it survives the loss of one
 * (documents/cluster.md, section 7.2).
 */
public interface DocumentReplicas {

    /** No replication: the book stays only on this node and no location is reported. */
    DocumentReplicas NONE = stored -> List.of();

    /**
     * Copies {@code stored} to other nodes until {@code DATALAKE_REPLICAS} nodes, this one included,
     * hold it complete.
     *
     * @return the crawlers ({@code host:port}) that hold the book, this one first
     * @throws ReplicationException if not enough nodes could store it
     */
    List<String> replicate(StoredBook stored) throws ReplicationException;
}
