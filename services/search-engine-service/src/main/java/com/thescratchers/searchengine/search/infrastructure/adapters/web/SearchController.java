package com.thescratchers.searchengine.search.infrastructure.adapters.web;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.domain.InvalidParameterException;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import com.thescratchers.searchengine.search.architecture.operations.SearchService;
import com.thescratchers.searchengine.search.infrastructure.adapters.web.ApiResponses.BookResponse;
import com.thescratchers.searchengine.search.infrastructure.adapters.web.ApiResponses.ErrorResponse;
import com.thescratchers.searchengine.search.infrastructure.adapters.web.ApiResponses.SearchResponse;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * HTTP layer of the front-end Search API ({@code GET /search}, {@code GET /books/{book_id}} and
 * {@code GET /search/filters}). It only translates between HTTP and the search core: parameters
 * are validated by {@link SearchQuery}, the use cases run in {@link SearchService}, and every
 * failure is mapped to the common error envelope with the status documented in
 * {@code documents/openapi.yaml}.
 */
public final class SearchController {

    private static final Logger LOG = LoggerFactory.getLogger(SearchController.class);
    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .serializeNulls()
            .create();
    private static final Pattern BOOK_ID_PATTERN = Pattern.compile("[1-9][0-9]{0,8}");

    private final SearchService service;

    public SearchController(SearchService service) {
        this.service = service;
    }

    /** Registers the routes and the error mapping on {@code app}. */
    public void register(Javalin app) {
        app.get("/search", this::search);
        app.get("/search/filters", this::filters);
        app.get("/books/{book_id}", this::book);

        app.exception(InvalidParameterException.class,
                (e, ctx) -> error(ctx, 400, "INVALID_PARAMETER", e.getMessage()));
        app.exception(IndexUnavailableException.class,
                (e, ctx) -> error(ctx, 503, "UNAVAILABLE", e.getMessage()));
        app.exception(Exception.class, (e, ctx) -> {
            LOG.error("Unexpected error on {} {}", ctx.method(), ctx.path(), e);
            error(ctx, 500, "INTERNAL_ERROR", "unexpected error");
        });
    }

    private void search(Context ctx) throws Exception {
        SearchQuery query = SearchQuery.parse(ctx.queryParam("q"), ctx.queryParam("author"),
                ctx.queryParam("language"), ctx.queryParam("year"), ctx.queryParam("offset"), ctx.queryParam("limit"));
        SearchPage page = service.search(query);
        json(ctx, 200, SearchResponse.of(query, page));
    }

    private void book(Context ctx) throws Exception {
        String rawId = ctx.pathParam("book_id");
        if (!BOOK_ID_PATTERN.matcher(rawId).matches()) {
            throw new InvalidParameterException("book_id must be a positive integer");
        }
        int bookId = Integer.parseInt(rawId);
        Optional<BookDetails> book = service.findBook(bookId);
        if (book.isPresent()) {
            json(ctx, 200, BookResponse.of(book.get()));
        } else {
            error(ctx, 404, "NOT_FOUND", "book " + bookId + " is not indexed");
        }
    }

    private void filters(Context ctx) throws Exception {
        json(ctx, 200, service.filterValues());
    }

    private static void error(Context ctx, int status, String code, String message) {
        json(ctx, status, ErrorResponse.of(code, message));
    }

    private static void json(Context ctx, int status, Object body) {
        ctx.status(status).contentType("application/json").result(GSON.toJson(body));
    }
}
