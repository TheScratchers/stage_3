package com.thescratchers.searchengine.crawler.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.BookDownloadedEvent;
import com.thescratchers.searchengine.crawler.architecture.model.IngestResult;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.model.StoredBook;
import com.thescratchers.searchengine.crawler.architecture.ports.BookDownloadedPublisher;
import com.thescratchers.searchengine.crawler.architecture.ports.DocumentReplicas;
import com.thescratchers.searchengine.crawler.architecture.ports.IngestionLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Ingestion use cases of the Crawler Service: ingest a book, report its status and list the
 * available books.
 *
 * <p>Ingesting a book is idempotent: a book already recorded as available in the
 * {@link IngestionLog} is not downloaded again, but its {@link BookDownloadedEvent} is published
 * again so that indexing is guaranteed to happen. Otherwise the book is downloaded and stored by
 * {@link BookDownloader}, copied to other nodes through {@link DocumentReplicas}, recorded as
 * available with the locations that hold it, and announced through the
 * {@link BookDownloadedPublisher} port. In the cluster the {@link IngestionLog} is the shared view
 * of every crawler (documents/cluster.md, section 7.2), so a book stored on another node is not
 * downloaded again. Depends only on ports, never on adapters.
 */
public final class IngestionService {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionService.class);
    private static final String HEADER_SUFFIX = ".header.txt";

    private final BookDownloader downloader;
    private final IngestionLog log;
    private final BookDownloadedPublisher publisher;
    private final DocumentReplicas replicas;

    /** Service without replication: every book stays only on this node (one machine, as in Stage 2). */
    public IngestionService(BookDownloader downloader, IngestionLog log, BookDownloadedPublisher publisher) {
        this(downloader, log, publisher, DocumentReplicas.NONE);
    }

    public IngestionService(BookDownloader downloader, IngestionLog log, BookDownloadedPublisher publisher,
                            DocumentReplicas replicas) {
        this.downloader = Objects.requireNonNull(downloader, "downloader");
        this.log = Objects.requireNonNull(log, "log");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.replicas = Objects.requireNonNull(replicas, "replicas");
    }

    /**
     * Makes {@code bookId} available in the datalake and announces it to the Indexer Service.
     *
     * @param bookId Project Gutenberg book id
     * @return {@code downloaded}, or {@code already_available} if no download was needed
     * @throws IllegalArgumentException  if {@code bookId <= 0}
     * @throws DownloadException         if downloading or splitting the book fails (recorded as failed)
     * @throws IOException               if the documents cannot be stored
     * @throws StorageException          if the ingestion log cannot be read or written
     * @throws ReplicationException      if fewer than {@code DATALAKE_REPLICAS} nodes could store it
     * @throws EventPublicationException if the event cannot be published; the book stays available
     */
    public IngestResult ingest(int bookId)
            throws DownloadException, IOException, StorageException, ReplicationException, EventPublicationException {
        return ingest(bookId, null);
    }

    /**
     * Same as {@link #ingest(int)}, carrying {@code taskId} in the {@code BookDownloaded} event so the
     * book can be followed across workers (cluster contract, section 10).
     */
    public IngestResult ingest(int bookId, String taskId)
            throws DownloadException, IOException, StorageException, ReplicationException, EventPublicationException {
        requireValidId(bookId);
        Optional<IngestionRecord> existing = log.findById(bookId);
        if (existing.isPresent() && existing.get().isAvailable()) {
            return announceAgain(existing.get(), taskId);
        }
        return downloadAndAnnounce(bookId, taskId);
    }

    /** Returns the ingestion status ({@code available} or {@code failed}) of {@code bookId}, if any. */
    public Optional<String> getStatus(int bookId) throws StorageException {
        requireValidId(bookId);
        return log.findById(bookId).map(IngestionRecord::status);
    }

    /** Returns the ids of every book available in the datalake, in ascending order. */
    public List<Integer> listAvailable() throws StorageException {
        return log.listAvailable();
    }

    private IngestResult announceAgain(IngestionRecord record, String taskId) throws EventPublicationException {
        int bookId = record.bookId();
        LOG.info("Book {} is already available in the datalake; skipping download and publishing event", bookId);
        publisher.publish(BookDownloadedEvent.of(bookId, record.headerPath(), record.bodyPath(), record.ingestedAt(), taskId,
                record.locations()));
        return new IngestResult(bookId, IngestResult.STATUS_ALREADY_AVAILABLE, prefixOf(record.headerPath(), bookId));
    }

    private IngestResult downloadAndAnnounce(int bookId, String taskId)
            throws DownloadException, IOException, StorageException, ReplicationException, EventPublicationException {
        StoredBook stored;
        try {
            stored = downloader.download(bookId);
        } catch (DownloadException e) {
            recordFailure(bookId, e);
            throw e;
        }
        String headerPath = stored.headerFile().toAbsolutePath().normalize().toString();
        String bodyPath = stored.bodyFile().toAbsolutePath().normalize().toString();
        List<String> locations = replicas.replicate(stored);
        log.recordAvailable(bookId, headerPath, bodyPath, stored.ingestedAt(), locations);
        publisher.publish(BookDownloadedEvent.of(bookId, headerPath, bodyPath, stored.ingestedAt(), taskId, locations));
        String prefix = stored.directory().resolve(String.valueOf(bookId)).toAbsolutePath().normalize().toString();
        return new IngestResult(bookId, IngestResult.STATUS_DOWNLOADED, prefix);
    }

    private void recordFailure(int bookId, DownloadException cause) throws StorageException {
        LOG.warn("Failed to download book {}: {}", bookId, cause.getMessage());
        if (!log.recordFailed(bookId, Instant.now())) {
            LOG.info("Book {} stays available: a concurrent attempt has already stored it", bookId);
        }
    }

    private static void requireValidId(int bookId) {
        if (bookId <= 0) {
            throw new IllegalArgumentException("book_id must be a positive integer but was " + bookId);
        }
    }

    /** Datalake prefix of a book's documents: the header path without {@value #HEADER_SUFFIX}. */
    private static String prefixOf(String headerPath, int bookId) {
        if (headerPath != null && headerPath.endsWith(HEADER_SUFFIX)) {
            return headerPath.substring(0, headerPath.length() - HEADER_SUFFIX.length());
        }
        return "datalake/" + bookId;
    }
}
