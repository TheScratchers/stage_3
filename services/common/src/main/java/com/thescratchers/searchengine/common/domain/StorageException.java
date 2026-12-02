package com.thescratchers.searchengine.common.domain;

/**
 * The storage behind a port (the ingestion log, the datamart, ...) could not be read or written.
 *
 * <p>Ports declare this exception instead of the exception of one technology, such as
 * {@link java.sql.SQLException}, so that the operations of a service do not depend on how its data
 * is stored and an adapter can be replaced (for example SQLite by a distributed in-memory store)
 * without touching them. Retrying later may succeed.
 */
public class StorageException extends Exception {

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
