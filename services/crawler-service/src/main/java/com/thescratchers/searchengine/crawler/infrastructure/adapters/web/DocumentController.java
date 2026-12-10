package com.thescratchers.searchengine.crawler.infrastructure.adapters.web;

import com.google.gson.JsonParseException;
import com.thescratchers.searchengine.common.infrastructure.DocumentsClient;
import com.thescratchers.searchengine.crawler.architecture.model.IngestionRecord;
import com.thescratchers.searchengine.crawler.architecture.model.SplitBook;
import com.thescratchers.searchengine.crawler.architecture.operations.DocumentService;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;

/**
 * HTTP layer of the internal datalake routes (documents/cluster.md, sections 6.3 and 7.2), over the
 * documents this node holds:
 * <ul>
 *   <li>{@code GET /documents}: every book held here, with its locations;</li>
 *   <li>{@code GET /documents/{book_id}}: one of them, or {@code 404};</li>
 *   <li>{@code GET /documents/{book_id}/header} and {@code /body}: its text, or {@code 404};</li>
 *   <li>{@code PUT /documents/{book_id}}: store a replica sent by another crawler; {@code 204} once
 *       it is complete and recorded.</li>
 * </ul>
 * Errors use the common envelope; other failures reach the {@code 500} handler of the app.
 */
public final class DocumentController {

    private final DocumentService documents;

    public DocumentController(DocumentService documents) {
        this.documents = documents;
    }

    /** Registers the routes on {@code app}. */
    public void register(Javalin app) {
        app.get("/documents", this::list);
        app.get("/documents/{book_id}", this::find);
        app.get("/documents/{book_id}/header", ctx -> read(ctx, DocumentService.Part.HEADER));
        app.get("/documents/{book_id}/body", ctx -> read(ctx, DocumentService.Part.BODY));
        app.put("/documents/{book_id}", this::store);
    }

    private void list(Context ctx) throws Exception {
        ctx.contentType("application/json").result(DocumentsClient.listingJson(
                documents.list().stream().map(DocumentController::toDocument).toList()));
    }

    private void find(Context ctx) throws Exception {
        Integer bookId = bookId(ctx);
        if (bookId == null) {
            return;
        }
        Optional<IngestionRecord> record = documents.find(bookId);
        if (record.isEmpty()) {
            notFound(ctx, bookId);
            return;
        }
        ctx.contentType("application/json").result(DocumentsClient.GSON.toJson(toDocument(record.get())));
    }

    private void read(Context ctx, DocumentService.Part part) throws Exception {
        Integer bookId = bookId(ctx);
        if (bookId == null) {
            return;
        }
        Optional<String> text = documents.read(bookId, part);
        if (text.isEmpty()) {
            notFound(ctx, bookId);
            return;
        }
        ctx.contentType("text/plain; charset=utf-8").result(text.get());
    }

    private void store(Context ctx) throws Exception {
        Integer bookId = bookId(ctx);
        if (bookId == null) {
            return;
        }
        DocumentsClient.Replica replica;
        Instant ingestedAt;
        try {
            replica = DocumentsClient.GSON.fromJson(ctx.body(), DocumentsClient.Replica.class);
            ingestedAt = replica == null || replica.ingestedAt() == null ? null : Instant.parse(replica.ingestedAt());
        } catch (JsonParseException | DateTimeParseException e) {
            replica = null;
            ingestedAt = null;
        }
        if (replica == null || replica.header() == null || replica.body() == null || ingestedAt == null) {
            error(ctx, 400, "INVALID_PARAMETER", "header, body and ingested_at are required");
            return;
        }
        documents.storeReplica(bookId, new SplitBook(replica.header(), replica.body()), ingestedAt,
                replica.locations());
        ctx.status(204);
    }

    private static DocumentsClient.Document toDocument(IngestionRecord record) {
        return new DocumentsClient.Document(record.bookId(), record.ingestedAt().toString(), record.locations());
    }

    /** The {@code book_id} path parameter, or {@code null} after answering {@code 400}. */
    private static Integer bookId(Context ctx) {
        try {
            int bookId = Integer.parseInt(ctx.pathParam("book_id"));
            if (bookId > 0) {
                return bookId;
            }
        } catch (NumberFormatException e) {
            // answered below
        }
        error(ctx, 400, "INVALID_PARAMETER", "book_id must be a positive integer");
        return null;
    }

    private static void notFound(Context ctx, int bookId) {
        error(ctx, 404, "NOT_FOUND", "Book " + bookId + " is not stored on this node");
    }

    private static void error(Context ctx, int status, String code, String message) {
        ctx.status(status).contentType("application/json")
                .result(DocumentsClient.GSON.toJson(Map.of("error", Map.of("code", code, "message", message))));
    }
}
