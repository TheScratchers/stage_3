package com.thescratchers.searchengine.common.infrastructure;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Client of the internal {@code /documents} routes that every crawler serves over its own datalake
 * (documents/cluster.md, section 7.2). A location is the {@code host:port} of a crawler.
 */
public final class DocumentsClient {

    /**
     * A document available on the crawler that answered.
     *
     * @param bookId     Project Gutenberg id
     * @param ingestedAt ISO-8601 UTC time the book was stored
     * @param locations  crawlers known to hold it, as {@code host:port}
     */
    public record Document(int bookId, String ingestedAt, List<String> locations) {

        public Document {
            locations = locations == null ? List.of() : List.copyOf(locations);
        }
    }

    /** Body of {@code PUT /documents/{book_id}}. */
    public record Replica(String header, String body, String ingestedAt, List<String> locations) {
    }

    /** Part of a document: {@code header} or {@code body}. */
    public static final String HEADER = "header";
    public static final String BODY = "body";

    /** JSON with {@code snake_case} names, as every API of the project. */
    public static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .create();

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration TRANSFER_TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    /** The document {@code bookId} if {@code location} holds it, or empty. */
    public Optional<Document> find(String location, int bookId) throws IOException {
        HttpResponse<String> response = send(location, "/documents/" + bookId, LOOKUP_TIMEOUT,
                HttpRequest.newBuilder().GET());
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        return Optional.of(GSON.fromJson(expect200(response), Document.class));
    }

    /** Every document {@code location} holds. */
    public List<Document> list(String location) throws IOException {
        HttpResponse<String> response = send(location, "/documents", TRANSFER_TIMEOUT, HttpRequest.newBuilder().GET());
        Listing listing = GSON.fromJson(expect200(response), Listing.class);
        return listing == null || listing.books() == null ? List.of() : listing.books();
    }

    /** The text of one {@code part} ({@link #HEADER} or {@link #BODY}) of {@code bookId} held by {@code location}. */
    public String read(String location, int bookId, String part) throws IOException {
        return expect200(send(location, "/documents/" + bookId + "/" + part, TRANSFER_TIMEOUT,
                HttpRequest.newBuilder().GET()));
    }

    /** Asks {@code location} to store a replica of {@code bookId}; returns once it holds it complete. */
    public void store(String location, int bookId, Replica replica) throws IOException {
        HttpResponse<String> response = send(location, "/documents/" + bookId, TRANSFER_TIMEOUT,
                HttpRequest.newBuilder().header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(GSON.toJson(replica))));
        if (response.statusCode() != 204 && response.statusCode() != 200) {
            throw new IOException(location + " answered " + response.statusCode() + " storing book " + bookId);
        }
    }

    private HttpResponse<String> send(String location, String path, Duration timeout, HttpRequest.Builder request)
            throws IOException {
        try {
            return http.send(request.uri(URI.create("http://" + location + path)).timeout(timeout).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted calling " + location + path);
        }
    }

    private static String expect200(HttpResponse<String> response) throws IOException {
        if (response.statusCode() != 200) {
            throw new IOException(response.uri() + " answered " + response.statusCode());
        }
        return response.body();
    }

    /** Body of {@code GET /documents}. */
    private record Listing(List<Document> books) {
    }

    /** JSON of {@code GET /documents}: {@code {"books":[...]}}. */
    public static String listingJson(List<Document> books) {
        return GSON.toJson(Map.of("books", books));
    }
}
