package com.thescratchers.searchengine.benchmarks.cluster;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Index freshness (statement section 4.2, documents/cluster.md section 9.1): the time from a completed
 * update to the moment every search instance serves it.
 *
 * <p>For each book it reads {@code indexed_at} from {@code GET /books/{id}} of every search instance,
 * re-indexes the book with {@code POST /index/update/{id}} on one indexer (it answers after the commit,
 * so that answer is the completed update) and then polls every instance, each from its own thread,
 * until it serves a different {@code indexed_at}. Every time is taken on this computer, so the clocks of
 * the nodes do not need to agree. The resolution is the poll interval plus one request.
 */
final class Freshness {

    /** When {@code instance} served the new version of {@code bookId}; {@code millis} is -1 if it never did. */
    record Sample(int bookId, String instance, long millis) {
    }

    private final Http http;
    private final Duration poll;
    private final Duration timeout;

    Freshness(Http http, Duration poll, Duration timeout) {
        this.http = http;
        this.poll = poll;
        this.timeout = timeout;
    }

    /**
     * @param indexer  base URL of the indexer that re-indexes the books, e.g. {@code http://n1:7002}
     * @param searches base URLs of the search instances to wait for (not the gateway)
     */
    List<Sample> run(List<Integer> books, String indexer, List<String> searches) throws Exception {
        List<Sample> samples = new ArrayList<>();
        ExecutorService pollers = Executors.newFixedThreadPool(searches.size());
        try {
            for (int book : books) {
                Map<String, String> before = new HashMap<>();
                for (String search : searches) {
                    before.put(search, indexedAt(search, book));
                }
                Http.Response update = http.post(indexer + "/index/update/" + book);
                if (!update.ok()) {
                    throw new IllegalStateException("POST /index/update/" + book + " on " + indexer
                            + " answered " + update.status() + " " + update.body());
                }
                long start = System.nanoTime();
                List<Future<Sample>> waits = new ArrayList<>();
                for (String search : searches) {
                    waits.add(pollers.submit(() -> waitForChange(book, search, before.get(search), start)));
                }
                for (Future<Sample> wait : waits) {
                    samples.add(wait.get());
                }
            }
        } finally {
            pollers.shutdownNow();
        }
        return samples;
    }

    private Sample waitForChange(int book, String search, String before, long start) throws InterruptedException {
        long deadline = start + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String now = indexedAt(search, book);
            if (now != null && !now.equals(before)) {
                return new Sample(book, search, (System.nanoTime() - start) / 1_000_000);
            }
            Thread.sleep(poll.toMillis());
        }
        return new Sample(book, search, -1);
    }

    /** {@code indexed_at} served by one search instance, or null if it does not serve the book. */
    private String indexedAt(String search, int book) {
        Http.Response response = http.get(search + "/books/" + book);
        if (!response.ok()) {
            return null;
        }
        JsonElement value = JsonParser.parseString(response.body()).getAsJsonObject().get("indexed_at");
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    /** {@code book_id,instance,visible_ms} rows, then one {@code all} row per book: the slowest instance. */
    static List<String> csv(List<Sample> samples) {
        List<String> lines = new ArrayList<>(List.of("book_id,instance,visible_ms"));
        samples.forEach(s -> lines.add(s.bookId() + "," + s.instance() + "," + s.millis()));
        allInstances(samples).forEach(s -> lines.add(s.bookId() + ",all," + s.millis()));
        return lines;
    }

    /** Per book, the time until every instance served it (-1 if one never did). */
    static List<Sample> allInstances(List<Sample> samples) {
        Map<Integer, Long> slowest = new LinkedHashMap<>();
        for (Sample s : samples) {
            slowest.merge(s.bookId(), s.millis(), (a, b) -> a < 0 || b < 0 ? -1 : Math.max(a, b));
        }
        List<Sample> all = new ArrayList<>();
        slowest.forEach((book, millis) -> all.add(new Sample(book, "all", millis)));
        return all;
    }

    /** One line per instance and one for {@code all}: count, not seen, p50, p95 and max in ms. */
    static List<String> summary(List<Sample> samples) {
        List<String> lines = new ArrayList<>(List.of("instance,books,not_seen,p50_ms,p95_ms,max_ms"));
        List<String> instances = samples.stream().map(Sample::instance).distinct().toList();
        for (String instance : instances) {
            lines.add(summaryLine(instance, samples.stream().filter(s -> s.instance().equals(instance)).toList()));
        }
        lines.add(summaryLine("all", allInstances(samples)));
        return lines;
    }

    private static String summaryLine(String instance, List<Sample> samples) {
        long[] seen = samples.stream().mapToLong(Sample::millis).filter(ms -> ms >= 0).sorted().toArray();
        return instance + "," + samples.size() + "," + (samples.size() - seen.length) + ","
                + percentile(seen, 50) + "," + percentile(seen, 95) + ","
                + (seen.length == 0 ? "" : String.valueOf(seen[seen.length - 1]));
    }

    /** Nearest-rank percentile of sorted values, empty when there are none (as in the load client). */
    static String percentile(long[] sorted, double percentile) {
        if (sorted.length == 0) {
            return "";
        }
        int rank = (int) Math.ceil(percentile / 100.0 * sorted.length);
        return String.valueOf(sorted[Math.max(0, rank - 1)]);
    }

    static boolean anyNotSeen(List<Sample> samples) {
        return samples.stream().anyMatch(s -> s.millis() < 0);
    }
}
