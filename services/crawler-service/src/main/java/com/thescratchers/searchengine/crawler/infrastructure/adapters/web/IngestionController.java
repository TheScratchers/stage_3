package com.thescratchers.searchengine.crawler.infrastructure.adapters.web;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.thescratchers.searchengine.common.infrastructure.RequestTracing;
import com.thescratchers.searchengine.common.infrastructure.TaskLog;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.domain.EventPublicationException;
import com.thescratchers.searchengine.crawler.architecture.domain.ReplicationException;
import com.thescratchers.searchengine.crawler.architecture.model.CrawlRequest;
import com.thescratchers.searchengine.crawler.architecture.model.IngestResult;
import com.thescratchers.searchengine.crawler.architecture.operations.CrawlScheduler;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * HTTP layer of the Ingestion API ({@code POST /ingest/{book_id}}, {@code GET /ingest/status/{book_id}},
 * {@code GET /ingest/list} and, when a {@link CrawlScheduler} is given, {@code POST /crawl/{book_id}}).
 * It only translates between HTTP and the use cases, and
 * maps every failure to the common error envelope with the status documented in
 * {@code documents/openapi.yaml}. Internal error details are logged, never returned to the client.
 */
public final class IngestionController {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionController.class);
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();

    private final IngestionService service;
    private final CrawlScheduler scheduler;

    public IngestionController(IngestionService service) {
        this(service, null);
    }

    /** @param scheduler crawl work queue, or {@code null} to leave {@code POST /crawl/{book_id}} out */
    public IngestionController(IngestionService service, CrawlScheduler scheduler) {
        this.service = service;
        this.scheduler = scheduler;
    }

    /** Registers the routes and the error mapping on {@code app}. */
    public void register(Javalin app) {
        app.post("/ingest/{book_id}", this::ingest);
        app.get("/ingest/status/{book_id}", this::status);
        app.get("/ingest/list", this::list);
        if (scheduler != null) {
            app.post("/crawl/{book_id}", this::crawl);
        }

        app.exception(InvalidBookIdException.class,
                (e, ctx) -> error(ctx, 400, "INVALID_PARAMETER", "book_id must be a positive integer"));
        app.exception(DownloadException.class, this::downloadFailed);
        app.exception(EventPublicationException.class, (e, ctx) -> {
            LOG.error("{}: {}", e.getMessage(), e.getCause() == null ? "" : e.getCause().getMessage());
            error(ctx, 503, "UNAVAILABLE", "Message broker is unavailable");
        });
        app.exception(ReplicationException.class, (e, ctx) -> {
            LOG.error(e.getMessage());
            error(ctx, 503, "UNAVAILABLE", "Not enough datalake replicas are reachable");
        });
        app.exception(Exception.class, (e, ctx) -> {
            LOG.error("Unexpected error on {} {}", ctx.method(), ctx.path(), e);
            error(ctx, 500, "INTERNAL_ERROR", "Internal server error");
        });
    }

    private void ingest(Context ctx) throws Exception {
        IngestResult result = service.ingest(bookId(ctx), RequestTracing.requestId(ctx));
        if (IngestResult.STATUS_ALREADY_AVAILABLE.equals(result.status())) {
            RequestTracing.outcome(ctx, TaskLog.DUPLICATE);
        }
        json(ctx, 200, result);
    }

    private void crawl(Context ctx) throws Exception {
        CrawlRequest request = scheduler.schedule(bookId(ctx));
        json(ctx, 202, Map.of("book_id", request.bookId(), "task_id", request.taskId(), "status", "queued"));
    }

    private void status(Context ctx) throws Exception {
        int bookId = bookId(ctx);
        Optional<String> status = service.getStatus(bookId);
        if (status.isPresent()) {
            json(ctx, 200, Map.of("book_id", bookId, "status", status.get()));
        } else {
            error(ctx, 404, "NOT_FOUND", "Book " + bookId + " has not been ingested");
        }
    }

    private void list(Context ctx) throws Exception {
        List<Integer> books = service.listAvailable();
        json(ctx, 200, Map.of("count", books.size(), "books", books));
    }

    private void downloadFailed(DownloadException e, Context ctx) {
        if (e.reason() == DownloadException.Reason.NOT_FOUND) {
            LOG.info("Book {} does not exist on Project Gutenberg", e.bookId());
            error(ctx, 404, "NOT_FOUND", "Book " + e.bookId() + " does not exist on Project Gutenberg");
            return;
        }
        LOG.warn("Upstream error while ingesting book {}: {}", e.bookId(), e.getMessage());
        error(ctx, 502, "UPSTREAM_ERROR", e.getMessage());
    }

    private static int bookId(Context ctx) {
        try {
            int bookId = Integer.parseInt(ctx.pathParam("book_id"));
            if (bookId > 0) {
                return bookId;
            }
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new InvalidBookIdException();
    }

    private static void error(Context ctx, int status, String code, String message) {
        json(ctx, status, Map.of("error", Map.of("code", code, "message", message == null ? "" : message)));
    }

    private static void json(Context ctx, int status, Object body) {
        ctx.status(status).contentType("application/json").result(GSON.toJson(body));
    }

    /** The {@code book_id} path parameter is not a positive integer. */
    private static final class InvalidBookIdException extends RuntimeException {
        InvalidBookIdException() {
            super("book_id must be a positive integer");
        }
    }
}
