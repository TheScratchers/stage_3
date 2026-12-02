package com.thescratchers.searchengine.crawler.infrastructure.adapters.gutenberg;

import com.thescratchers.searchengine.common.infrastructure.Config;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.ports.BookTextSource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@link BookTextSource} adapter that downloads the plain-text edition of a book from Project
 * Gutenberg over HTTP.
 *
 * <p>A single {@link HttpClient} is shared by every call (it is thread-safe and keeps connections
 * alive). Each download has one deadline that covers the whole exchange: connecting, receiving the
 * headers <em>and</em> receiving the complete body. {@link HttpRequest.Builder#timeout} alone is not
 * enough, because on Java 17 it stops counting once the response headers arrive, so a server that
 * sends the headers and then trickles the body could block a request thread for ever. When the
 * deadline passes the exchange is cancelled and its connection released.
 */
public final class GutenbergHttpClient implements BookTextSource {

    /** Setting with the Gutenberg base URL (default {@value #DEFAULT_BASE_URL}). */
    public static final String BASE_URL_KEY = "GUTENBERG_BASE_URL";
    /** Setting with the deadline of a whole download, in seconds (default {@value #DEFAULT_TIMEOUT_SECONDS}). */
    public static final String TIMEOUT_KEY = "GUTENBERG_TIMEOUT_SECONDS";

    private static final String DEFAULT_BASE_URL = "https://www.gutenberg.org";
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;

    private final String baseUrl;
    private final Duration timeout;
    private final HttpClient http;

    public GutenbergHttpClient(String baseUrl, Duration timeout) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeout = timeout;
        this.http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(timeout)
                .build();
    }

    /** Client configured from {@code GUTENBERG_BASE_URL} and {@code GUTENBERG_TIMEOUT_SECONDS}. */
    public static GutenbergHttpClient fromConfig() {
        return new GutenbergHttpClient(Config.get(BASE_URL_KEY, DEFAULT_BASE_URL),
                Duration.ofSeconds(Config.getInt(TIMEOUT_KEY, DEFAULT_TIMEOUT_SECONDS)));
    }

    /** URL of the plain-text edition of {@code bookId}. */
    public URI urlOf(int bookId) {
        return URI.create(baseUrl + "/cache/epub/" + bookId + "/pg" + bookId + ".txt");
    }

    /**
     * Returns the full raw text of {@code bookId}.
     *
     * @throws DownloadException {@code NOT_FOUND} on HTTP 404, {@code UPSTREAM_ERROR} on any other
     *                           status, timeout or network failure
     */
    @Override
    public String fetch(int bookId) throws DownloadException {
        HttpRequest request = HttpRequest.newBuilder(urlOf(bookId)).timeout(timeout).GET().build();
        HttpResponse<String> response = exchange(bookId, request);
        if (response.statusCode() == 404) {
            throw new DownloadException(bookId, DownloadException.Reason.NOT_FOUND,
                    "not found on Gutenberg (" + request.uri() + ")");
        }
        if (response.statusCode() != 200) {
            throw new DownloadException(bookId, DownloadException.Reason.UPSTREAM_ERROR,
                    "Gutenberg answered HTTP " + response.statusCode());
        }
        return response.body();
    }

    /**
     * Sends {@code request} and waits for the complete response, body included, for at most
     * {@link #timeout}; on expiry the exchange is cancelled.
     */
    private HttpResponse<String> exchange(int bookId, HttpRequest request) throws DownloadException {
        CompletableFuture<HttpResponse<String>> pending =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw timedOut(bookId, e);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new DownloadException(bookId, DownloadException.Reason.UPSTREAM_ERROR, "download interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof HttpTimeoutException) {
                throw timedOut(bookId, cause);
            }
            throw new DownloadException(bookId, DownloadException.Reason.UPSTREAM_ERROR,
                    "cannot reach Gutenberg: " + cause.getMessage(), cause);
        }
    }

    private DownloadException timedOut(int bookId, Throwable cause) {
        return new DownloadException(bookId, DownloadException.Reason.UPSTREAM_ERROR,
                "Gutenberg did not deliver the book within " + timeout.toMillis() + " ms", cause);
    }
}
