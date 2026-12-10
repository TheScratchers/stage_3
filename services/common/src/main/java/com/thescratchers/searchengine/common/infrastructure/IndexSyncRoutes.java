package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.ChangePage;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;

/**
 * {@code GET /index/versions} and {@code GET /index/changes} of Design A (documents/cluster.md,
 * section 9.1), served by indexers over their {@code datamart.db} and by search copies over
 * {@code search-copy.db}.
 *
 * <p>The routes answer their own errors with the common error envelope, so they do not depend on
 * the exception handlers of the service that registers them. Fields are {@code snake_case}; fields
 * with no value (for example the title of a removed book) are omitted.
 */
public final class IndexSyncRoutes {

    /** Changes per page when {@code limit} is not given. */
    public static final int DEFAULT_LIMIT = 10;

    /** Largest {@code limit} accepted: a page carries the complete postings of every book in it. */
    public static final int MAX_LIMIT = 100;

    /** Serializer of the bodies, also used by the clients that read them. */
    public static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();

    private static final Logger LOG = LoggerFactory.getLogger(IndexSyncRoutes.class);

    private final SqliteIndexChanges feed;

    /** Serves the change feed {@code feed}. */
    public IndexSyncRoutes(SqliteIndexChanges feed) {
        this.feed = feed;
    }

    /** Registers both routes on {@code app}. */
    public void register(Javalin app) {
        app.get("/index/versions", this::versions);
        app.get("/index/changes", this::changes);
    }

    private void versions(Context ctx) {
        try {
            json(ctx, 200, new VersionsResponse(feed.versions()));
        } catch (StorageException e) {
            unavailable(ctx, e);
        }
    }

    private void changes(Context ctx) {
        String origin = ctx.queryParam("origin");
        if (origin == null || origin.isBlank()) {
            error(ctx, 400, "INVALID_PARAMETER", "origin is required");
            return;
        }
        Optional<Long> after = parse(ctx.queryParam("after"), 0);
        if (after.isEmpty() || after.get() < 0) {
            error(ctx, 400, "INVALID_PARAMETER", "after must be an integer, 0 or greater");
            return;
        }
        Optional<Long> limit = parse(ctx.queryParam("limit"), DEFAULT_LIMIT);
        if (limit.isEmpty() || limit.get() < 1 || limit.get() > MAX_LIMIT) {
            error(ctx, 400, "INVALID_PARAMETER", "limit must be between 1 and " + MAX_LIMIT);
            return;
        }
        try {
            Optional<ChangePage> page = feed.changesAfter(origin, after.get(), limit.get().intValue());
            if (page.isPresent()) {
                json(ctx, 200, page.get());
            } else {
                error(ctx, 404, "NOT_FOUND", "index origin " + origin + " is not held here");
            }
        } catch (StorageException e) {
            unavailable(ctx, e);
        }
    }

    /** Parses an optional integer parameter: {@code fallback} when absent, empty when not a number. */
    private static Optional<Long> parse(String raw, long fallback) {
        if (raw == null) {
            return Optional.of(fallback);
        }
        try {
            return Optional.of(Long.parseLong(raw));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static void unavailable(Context ctx, StorageException e) {
        LOG.warn("Cannot serve {} {}: {}", ctx.method(), ctx.path(), e.getMessage());
        error(ctx, 503, "UNAVAILABLE", "the index cannot be read");
    }

    private static void error(Context ctx, int status, String code, String message) {
        json(ctx, status, Map.of("error", Map.of("code", code, "message", message)));
    }

    private static void json(Context ctx, int status, Object body) {
        ctx.status(status).contentType("application/json").result(GSON.toJson(body));
    }

    /** Body of {@code GET /index/versions}. */
    public record VersionsResponse(Map<String, Long> versions) {
    }
}
