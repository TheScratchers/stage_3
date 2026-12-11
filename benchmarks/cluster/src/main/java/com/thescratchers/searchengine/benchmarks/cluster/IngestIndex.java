package com.thescratchers.searchengine.benchmarks.cluster;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ingestion and indexing rate of one batch of books (statement section 4.2), with explicit completion
 * points.
 *
 * <p>It queues every book with {@code POST /crawl/{id}}, spread over the crawlers, and then polls until
 * the batch is complete. Ingestion is complete when every book is in {@code GET /ingest/list} (the
 * shared ingestion log). Indexing is complete when the indexers count the whole batch more than at
 * the start ({@code books_indexed} of {@code GET /index/status}) and ingestion is complete: in design A
 * each indexer has its own datamart with only the books it indexed, so the counts are added; in design
 * B every indexer sees the whole distributed index, and so do indexers that share one datamart
 * ({@code start-all} on one computer), so the largest count is used. Both rates are measured from the
 * first request, so indexing includes the ingestion it waits for; the report states it.
 *
 * <p>With search instances, it also waits until every one of them serves the whole batch
 * ({@code total_books} of {@code GET /search/filters}): in design A the copies pull the changes after
 * the indexers commit them, in design B they are visible at the commit. They are polled only once
 * indexing is complete, so the indexing time is the same with and without them.
 */
final class IngestIndex {

    /** How the {@code books_indexed} of several indexers make the index size. */
    enum Count { SUM, MAX }

    /** One poll: milliseconds since the first request, books ingested and books indexed of the batch. */
    record Progress(long millis, int ingested, int indexed) {
    }

    /** Completion times in ms since the first request; -1 if not reached before the timeout, or not measured. */
    record Result(int books, long ingestedMillis, long indexedMillis, long visibleMillis, List<Progress> progress) {

        List<String> summary() {
            return List.of("books,ingest_s,ingest_docs_per_s,index_s,index_books_per_s,visible_s",
                    books + "," + seconds(ingestedMillis) + "," + rate(ingestedMillis) + ","
                            + seconds(indexedMillis) + "," + rate(indexedMillis) + "," + seconds(visibleMillis));
        }

        private String seconds(long millis) {
            return millis < 0 ? "" : String.format(Locale.ROOT, "%.3f", millis / 1000.0);
        }

        private String rate(long millis) {
            return millis <= 0 ? "" : String.format(Locale.ROOT, "%.2f", books * 1000.0 / millis);
        }
    }

    private final Http http;
    private final Duration poll;
    private final Duration timeout;

    IngestIndex(Http http, Duration poll, Duration timeout) {
        this.http = http;
        this.poll = poll;
        this.timeout = timeout;
    }

    /** Runs the batch; {@code searches} may be empty, and then visibility is not measured. */
    Result run(List<Integer> books, List<String> crawlers, List<String> indexers, Count count, List<String> searches)
            throws InterruptedException {
        Set<Integer> already = ingested(crawlers, books);
        if (!already.isEmpty()) {
            // A book that is already available is only announced again: it would never raise the count.
            throw new IllegalStateException("Already ingested, start from an empty cluster: " + already);
        }
        int indexedAtStart = indexed(indexers, count);
        int visibleAtStart = visible(searches);
        long start = System.nanoTime();
        for (int i = 0; i < books.size(); i++) {
            queue(crawlers.get(i % crawlers.size()), books.get(i));
        }
        List<Progress> progress = new ArrayList<>();
        long ingestedMillis = -1;
        long indexedMillis = -1;
        while (indexedMillis < 0 && System.nanoTime() - start < timeout.toNanos()) {
            int ingested = ingested(crawlers, books).size();
            int indexed = indexed(indexers, count) - indexedAtStart;
            long millis = (System.nanoTime() - start) / 1_000_000;
            progress.add(new Progress(millis, ingested, indexed));
            if (ingestedMillis < 0 && ingested == books.size()) {
                ingestedMillis = millis;
            }
            // A book indexed twice (redelivered event) inflates a sum, so the batch must be ingested too.
            if (ingestedMillis >= 0 && indexed >= books.size()) {
                indexedMillis = millis;
            }
            if (indexedMillis < 0) {
                Thread.sleep(poll.toMillis());
            }
        }
        long visibleMillis = -1;
        while (!searches.isEmpty() && indexedMillis >= 0 && visibleMillis < 0
                && System.nanoTime() - start < timeout.toNanos()) {
            if (visible(searches) == visibleAtStart + books.size()) {
                visibleMillis = (System.nanoTime() - start) / 1_000_000;
            } else {
                Thread.sleep(poll.toMillis());
            }
        }
        return new Result(books.size(), ingestedMillis, indexedMillis, visibleMillis, progress);
    }

    /** {@code POST /crawl/{id}}; a 503 (no broker) is repeated, as the load-corpus scripts do. */
    private void queue(String crawler, int book) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            Http.Response response = http.post(crawler + "/crawl/" + book);
            if (response.status() == 202) {
                return;
            }
            if (attempt == 10) {
                throw new IllegalStateException("POST /crawl/" + book + " on " + crawler + " answered "
                        + response.status() + " " + response.body());
            }
            Thread.sleep(1000);
        }
    }

    /** Books of the batch in the ingestion log, from the first crawler that answers. */
    private Set<Integer> ingested(List<String> crawlers, List<Integer> books) {
        for (String crawler : crawlers) {
            Http.Response response = http.get(crawler + "/ingest/list");
            if (response.ok()) {
                Set<Integer> available = new HashSet<>();
                for (JsonElement id : JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("books")) {
                    available.add(id.getAsInt());
                }
                available.retainAll(books);
                return available;
            }
        }
        throw new IllegalStateException("No crawler answers GET /ingest/list: " + crawlers);
    }

    /** Books in the index, from the indexers that answer. */
    private int indexed(List<String> indexers, Count count) {
        int total = 0;
        for (String indexer : indexers) {
            Http.Response response = http.get(indexer + "/index/status");
            if (response.ok()) {
                JsonObject status = JsonParser.parseString(response.body()).getAsJsonObject();
                int books = status.get("books_indexed").getAsInt();
                total = count == Count.SUM ? total + books : Math.max(total, books);
            }
        }
        return total;
    }

    /** Books served by the search instance that serves the fewest; one that does not answer serves none. */
    private int visible(List<String> searches) {
        int fewest = Integer.MAX_VALUE;
        for (String search : searches) {
            Http.Response response = http.get(search + "/search/filters");
            fewest = Math.min(fewest, response.ok()
                    ? JsonParser.parseString(response.body()).getAsJsonObject().get("total_books").getAsInt() : 0);
        }
        return fewest;
    }

    static List<String> progressCsv(Result result) {
        List<String> lines = new ArrayList<>(List.of("elapsed_ms,ingested,indexed"));
        result.progress().forEach(p -> lines.add(p.millis() + "," + p.ingested() + "," + p.indexed()));
        return lines;
    }
}
