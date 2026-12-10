package com.thescratchers.searchengine.search.infrastructure.adapters.hazelcast;

import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.HazelcastIndex;
import com.thescratchers.searchengine.common.model.IndexedBook;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.FilterValues;
import com.thescratchers.searchengine.search.architecture.model.FilterValues.LanguageCount;
import com.thescratchers.searchengine.search.architecture.model.FilterValues.YearCount;
import com.thescratchers.searchengine.search.architecture.model.SearchHit;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import com.thescratchers.searchengine.search.architecture.ports.IndexReader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * {@link IndexReader} adapter over the distributed index of Design B (documents/cluster.md, section
 * 9.2). The search instance is a Hazelcast client: it holds no data and each read goes straight to
 * the members that own the partitions.
 *
 * <p>A search reads the postings of its terms with {@link HazelcastIndex#read}, which keeps only the
 * committed generation of each book, and then applies the rules of {@code documents/contracts.md}
 * in memory: a book matches when it holds every term, its score is the sum of the frequencies of
 * the terms, and the filters apply to its {@code books} entry. The result is ordered like the
 * SQLite adapter, by score descending and then by {@code book_id} ascending.
 *
 * <p>An empty index is a valid index here, so {@link IndexUnavailableException} is never thrown:
 * the client being unreachable is reported as the {@link StorageException} of the port, and the
 * readiness of the instance tells the gateway to stop sending it requests.
 */
public final class HazelcastIndexReader implements IndexReader {

    private final HazelcastInstance hazelcast;

    public HazelcastIndexReader(HazelcastInstance hazelcast) {
        this.hazelcast = hazelcast;
    }

    @Override
    public SearchPage search(SearchQuery query) throws StorageException {
        HazelcastIndex.Read read = call("run the search", () -> HazelcastIndex.read(hazelcast, query.terms()));

        Map<Integer, Long> scores = null;
        for (String term : query.terms()) {
            Map<Integer, Integer> frequencies = read.frequencies().getOrDefault(term, Map.of());
            if (scores == null) {
                scores = new HashMap<>();
                for (Map.Entry<Integer, Integer> entry : frequencies.entrySet()) {
                    scores.put(entry.getKey(), (long) entry.getValue());
                }
            } else {
                Map<Integer, Long> previous = scores;
                scores = new HashMap<>();
                for (Map.Entry<Integer, Integer> entry : frequencies.entrySet()) {
                    Long score = previous.get(entry.getKey());
                    if (score != null) {
                        scores.put(entry.getKey(), score + entry.getValue());
                    }
                }
            }
        }
        if (scores == null) {
            return new SearchPage(0, Collections.emptyList());
        }

        List<SearchHit> hits = new ArrayList<>();
        for (Map.Entry<Integer, Long> entry : scores.entrySet()) {
            IndexedBook book = read.books().get(entry.getKey());
            if (book != null && passes(book, query)) {
                hits.add(new SearchHit(book.record(), entry.getValue()));
            }
        }
        hits.sort(Comparator.comparingLong(SearchHit::score).reversed()
                .thenComparingInt(hit -> hit.book().bookId()));

        int total = hits.size();
        if (query.offset() >= total) {
            return new SearchPage(total, Collections.emptyList());
        }
        return new SearchPage(total, List.copyOf(hits.subList(query.offset(), Math.min(total, query.offset() + query.limit()))));
    }

    @Override
    public Optional<BookDetails> findBook(int bookId) throws StorageException {
        IndexedBook book = call("read book " + bookId, () -> HazelcastIndex.books(hazelcast).get(bookId));
        return Optional.ofNullable(book)
                .map(found -> new BookDetails(found.record(), Instant.ofEpochMilli(found.indexedAt()).toString()));
    }

    @Override
    public FilterValues filterValues() throws StorageException {
        List<IndexedBook> books = call("list the books", () -> List.copyOf(HazelcastIndex.books(hazelcast).values()));
        Map<String, Integer> languages = new TreeMap<>();
        Map<Integer, Integer> years = new TreeMap<>();
        long newest = Long.MIN_VALUE;
        for (IndexedBook book : books) {
            if (book.language() != null) {
                languages.merge(book.language(), 1, Integer::sum);
            }
            if (book.year() != null) {
                years.merge(book.year(), 1, Integer::sum);
            }
            newest = Math.max(newest, book.indexedAt());
        }
        return new FilterValues(books.size(),
                languages.entrySet().stream().map(e -> new LanguageCount(e.getKey(), e.getValue())).toList(),
                years.entrySet().stream().map(e -> new YearCount(e.getKey(), e.getValue())).toList(),
                books.isEmpty() ? null : Instant.ofEpochMilli(newest).toString());
    }

    /** The filters of {@code GET /search}: author is a case-insensitive substring, the rest are equalities. */
    private static boolean passes(IndexedBook book, SearchQuery query) {
        if (query.author() != null
                && (book.author() == null || !book.author().toLowerCase(Locale.ROOT).contains(query.author().toLowerCase(Locale.ROOT)))) {
            return false;
        }
        if (query.language() != null && !query.language().equals(book.language())) {
            return false;
        }
        return query.year() == null || query.year().equals(book.year());
    }

    /**
     * Runs {@code body}, reporting what Hazelcast throws when the cluster cannot serve it (a client
     * that is not connected, or already shut down) as the {@link StorageException} of the port.
     */
    private static <T> T call(String action, Supplier<T> body) throws StorageException {
        try {
            return body.get();
        } catch (HazelcastException | IllegalStateException e) {
            throw new StorageException("Could not " + action + " in the Hazelcast index", e);
        }
    }
}
