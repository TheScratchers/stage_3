package com.thescratchers.searchengine.search.infrastructure.adapters.peers;

import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.search.architecture.ports.PeerFeeds;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * {@link PeerFeeds} adapter over HTTP: calls the routes of {@link IndexSyncRoutes} on the peer and
 * reads the bodies with the same serializer that wrote them. A peer that does not answer within
 * {@link #REQUEST_TIMEOUT} counts as down (documents/cluster.md, section 9.1).
 */
public final class HttpPeerFeeds implements PeerFeeds {

    /** Time to open a connection to a peer. */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);

    /** Time for a whole request, as in the contract's catch-up ("timeout 3 s"). */
    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    @Override
    public Map<String, Long> versions(String peer) throws IOException {
        HttpResponse<String> response = get(peer, "/index/versions");
        if (response.statusCode() != 200) {
            throw new IOException(response.uri() + " answered " + response.statusCode());
        }
        IndexSyncRoutes.VersionsResponse body = parse(response, IndexSyncRoutes.VersionsResponse.class);
        return body.versions() == null ? Map.of() : body.versions();
    }

    @Override
    public Optional<ChangePage> changes(String peer, String origin, long after, int limit) throws IOException {
        HttpResponse<String> response = get(peer, "/index/changes?origin="
                + URLEncoder.encode(origin, StandardCharsets.UTF_8) + "&after=" + after + "&limit=" + limit);
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        if (response.statusCode() != 200) {
            throw new IOException(response.uri() + " answered " + response.statusCode());
        }
        return Optional.of(parse(response, ChangePage.class));
    }

    private HttpResponse<String> get(String peer, String pathAndQuery) throws IOException {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + peer + pathAndQuery))
                    .timeout(REQUEST_TIMEOUT)
                    .GET()
                    .build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted calling " + peer + pathAndQuery);
        } catch (IllegalArgumentException e) {
            // A malformed INDEX_PEERS entry: only this peer is skipped, not the whole round.
            throw new IOException("Invalid peer address " + peer, e);
        }
    }

    private static <T> T parse(HttpResponse<String> response, Class<T> type) throws IOException {
        try {
            T body = IndexSyncRoutes.GSON.fromJson(response.body(), type);
            if (body == null) {
                throw new IOException(response.uri() + " answered an empty body");
            }
            return body;
        } catch (RuntimeException e) {
            // JsonParseException, or a record constructor that rejected a missing field (wrapped by Gson).
            throw new IOException(response.uri() + " answered an unreadable body", e);
        }
    }
}
