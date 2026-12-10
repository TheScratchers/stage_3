package com.thescratchers.searchengine.common.infrastructure;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.thescratchers.searchengine.common.model.IndexedBook;
import com.thescratchers.searchengine.common.model.TermPostings;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The maps of the Design B index and the rule to read them (documents/cluster.md, section 9.2),
 * shared by the indexer that writes them and the search instances that read them.
 *
 * <p>An update of a book writes the postings of a new generation, then commits by putting the
 * {@code books} entry with that generation, then removes the other generations. {@link #read} reads
 * the postings first and {@code books} next and keeps only the postings of the committed generation,
 * so it sees each book in its previous or in its new version.
 */
public final class HazelcastIndex {

    /** {@code book_id} → {@link IndexedBook}. */
    public static final String BOOKS = "books";
    /** term → {@link TermPostings}. */
    public static final String POSTINGS = "postings";
    /** {@code book_id} → every term that may hold postings of the book. */
    public static final String BOOK_TERMS = "book_terms";
    public static final List<String> MAPS = List.of(BOOKS, POSTINGS, BOOK_TERMS);

    /** Rounds of {@link #read} before it settles for postings of a generation that is no longer current. */
    static final int READ_ATTEMPTS = 3;

    private HazelcastIndex() {
    }

    public static IMap<Integer, IndexedBook> books(HazelcastInstance hazelcast) {
        return hazelcast.getMap(BOOKS);
    }

    public static IMap<String, TermPostings> postings(HazelcastInstance hazelcast) {
        return hazelcast.getMap(POSTINGS);
    }

    public static IMap<Integer, String[]> bookTerms(HazelcastInstance hazelcast) {
        return hazelcast.getMap(BOOK_TERMS);
    }

    /**
     * What the index holds for some terms.
     *
     * @param frequencies term → {@code book_id} → frequency, for the committed version of each book
     * @param books       the committed {@code books} entry of every book in {@code frequencies}
     */
    public record Read(Map<String, Map<Integer, Integer>> frequencies, Map<Integer, IndexedBook> books) {
    }

    /**
     * Reads the postings of {@code terms} and the books they name, keeping only the committed
     * generation of each book.
     *
     * <p>A book whose postings of a term are all of another generation may have been committed after
     * that term was read (section 9.2): the postings are read again, up to {@value #READ_ATTEMPTS}
     * times. A book whose new version simply lacks the term also looks like that until the old
     * generation is removed, so the last round accepts it as it is.
     */
    public static Read read(HazelcastInstance hazelcast, Collection<String> terms) {
        Set<String> keys = new HashSet<>(terms);
        for (int attempt = 1; ; attempt++) {
            Map<String, TermPostings> postings = postings(hazelcast).getAll(keys);
            Set<Integer> bookIds = new HashSet<>();
            postings.values().forEach(p -> Arrays.stream(p.bookIds()).forEach(bookIds::add));
            Map<Integer, IndexedBook> books = books(hazelcast).getAll(bookIds);

            Map<String, Map<Integer, Integer>> frequencies = new HashMap<>();
            Map<Integer, IndexedBook> found = new HashMap<>();
            boolean stale = false;
            for (Map.Entry<String, TermPostings> entry : postings.entrySet()) {
                TermPostings termPostings = entry.getValue();
                Map<Integer, Integer> current = new HashMap<>();
                Set<Integer> otherGeneration = new HashSet<>();
                for (int i = 0; i < termPostings.size(); i++) {
                    IndexedBook book = books.get(termPostings.bookIds()[i]);
                    if (book == null) {
                        continue;
                    }
                    if (termPostings.generations()[i] == book.generation()) {
                        current.put(book.bookId(), termPostings.frequencies()[i]);
                        found.put(book.bookId(), book);
                    } else {
                        otherGeneration.add(book.bookId());
                    }
                }
                otherGeneration.removeAll(current.keySet());
                stale |= !otherGeneration.isEmpty();
                if (!current.isEmpty()) {
                    frequencies.put(entry.getKey(), current);
                }
            }
            if (!stale || attempt == READ_ATTEMPTS) {
                return new Read(frequencies, found);
            }
        }
    }
}
