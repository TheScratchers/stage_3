package com.thescratchers.searchengine.search.infrastructure.adapters.hazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.thescratchers.searchengine.common.infrastructure.HazelcastIndex;
import com.thescratchers.searchengine.common.infrastructure.HazelcastSettings;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.IndexedBook;
import com.thescratchers.searchengine.common.model.TermPostings;
import com.thescratchers.searchengine.search.architecture.model.FilterValues;
import com.thescratchers.searchengine.search.architecture.model.SearchHit;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Design B reader against a real member and a client on localhost. The maps are filled directly
 * with the layout of documents/cluster.md, section 9.2, so the reader is tested apart from the writer.
 */
class HazelcastIndexReaderTest {

    private static final long GEN_NEW = 20;
    private static final long GEN_OLD = 10;
    private static HazelcastInstance member;
    private static HazelcastInstance client;
    private static HazelcastIndexReader reader;

    @BeforeAll
    static void startCluster() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        HazelcastSettings settings = new HazelcastSettings(List.of("127.0.0.1:" + port), port, 0,
                "reader-" + UUID.randomUUID(), null, false);
        member = Hazelcast.newHazelcastInstance(settings.memberConfig().setProperty("hazelcast.wait.seconds.before.join", "0"));
        client = HazelcastClient.newHazelcastClient(settings.clientConfig());
        reader = new HazelcastIndexReader(client);
    }

    @AfterAll
    static void stopCluster() {
        client.shutdown();
        Hazelcast.shutdownAll();
    }

    @BeforeEach
    void clearIndex() {
        HazelcastIndex.MAPS.forEach(map -> member.getMap(map).clear());
    }

    private static void book(int id, String title, String author, String language, Integer year, long indexedAt,
                             long generation, Map<String, Integer> terms) {
        HazelcastIndex.books(member).put(id, IndexedBook.of(new BookRecord(id, title, author, language, year), indexedAt, generation));
        terms.forEach((term, frequency) -> posting(term, id, generation, frequency));
    }

    private static void posting(String term, int id, long generation, int frequency) {
        TermPostings current = HazelcastIndex.postings(member).getOrDefault(term, TermPostings.EMPTY);
        HazelcastIndex.postings(member).put(term, current.with(id, generation, frequency));
    }

    private static SearchQuery query(String q, String author, String language, String year, String offset, String limit) {
        return SearchQuery.parse(q, author, language, year, offset, limit);
    }

    private static List<Integer> ids(SearchPage page) {
        return page.hits().stream().map(hit -> hit.book().bookId()).toList();
    }

    private void corpus() {
        book(11, "Alice", "Carroll, Lewis", "en", 2008, 1000, GEN_NEW, Map.of("alice", 5, "rabbit", 2, "time", 1));
        book(12, "Moby Dick", "Melville, Herman", "en", 2001, 2000, GEN_NEW, Map.of("whale", 9, "time", 4));
        book(13, "Candide", "Voltaire", "fr", 2006, 3000, GEN_NEW, Map.of("time", 4, "whale", 1));
        book(14, "Sin autor", null, null, null, 4000, GEN_NEW, Map.of("time", 1));
    }

    @Test
    void booksMustHoldEveryTermAndAreOrderedByScoreThenBookId() throws Exception {
        corpus();

        SearchPage time = reader.search(query("time", null, null, null, null, null));
        assertEquals(4, time.total());
        assertEquals(List.of(12, 13, 11, 14), ids(time));
        assertEquals(List.of(4L, 4L, 1L, 1L), time.hits().stream().map(SearchHit::score).toList());

        SearchPage both = reader.search(query("whale time", null, null, null, null, null));
        assertEquals(List.of(12, 13), ids(both));
        assertEquals(List.of(13L, 5L), both.hits().stream().map(SearchHit::score).toList());

        assertEquals(0, reader.search(query("whale rabbit", null, null, null, null, null)).total());
        assertEquals(0, reader.search(query("zxqv", null, null, null, null, null)).total());
    }

    @Test
    void filtersLikeTheSqliteReader() throws Exception {
        corpus();

        assertEquals(List.of(11), ids(reader.search(query("time", "CARROLL", null, null, null, null))));
        assertEquals(List.of(13), ids(reader.search(query("time", null, "fr", null, null, null))));
        assertEquals(List.of(12), ids(reader.search(query("time", null, null, "2001", null, null))));
        assertEquals(List.of(12), ids(reader.search(query("time", "mel", "en", "2001", null, null))));
        assertEquals(0, reader.search(query("time", "nobody", null, null, null, null)).total(),
                "a book with no author never matches an author filter");
    }

    @Test
    void pagesKeepTheTotal() throws Exception {
        corpus();

        SearchPage page = reader.search(query("time", null, null, null, "1", "2"));
        assertEquals(4, page.total());
        assertEquals(List.of(13, 11), ids(page));
        assertEquals(List.of(), ids(reader.search(query("time", null, null, null, "4", "2"))));
    }

    @Test
    void ignoresThePostingsOfAGenerationThatIsNotTheCommittedOne() throws Exception {
        corpus();
        posting("whale", 11, GEN_OLD, 50);                      // an old generation of book 11
        HazelcastIndex.books(member).put(11, IndexedBook.of(new BookRecord(11, "Alice", "Carroll, Lewis", "en", 2008), 1000, GEN_NEW));
        posting("ghost", 99, GEN_NEW, 3);                       // postings of a book with no committed entry

        assertEquals(List.of(12, 13), ids(reader.search(query("whale", null, null, null, null, null))));
        assertEquals(0, reader.search(query("ghost", null, null, null, null, null)).total());
    }

    @Test
    void readsABookAndTheFilterValues() throws Exception {
        corpus();

        var found = reader.findBook(12).orElseThrow();
        assertEquals(new BookRecord(12, "Moby Dick", "Melville, Herman", "en", 2001), found.book());
        assertEquals(Instant.ofEpochMilli(2000).toString(), found.indexedAt());
        assertTrue(reader.findBook(999).isEmpty());

        FilterValues filters = reader.filterValues();
        assertEquals(4, filters.totalBooks());
        assertEquals(List.of(new FilterValues.LanguageCount("en", 2), new FilterValues.LanguageCount("fr", 1)), filters.languages());
        assertEquals(List.of(2001, 2006, 2008), filters.years().stream().map(FilterValues.YearCount::year).toList());
        assertEquals(Instant.ofEpochMilli(4000).toString(), filters.indexUpdatedAt());
    }

    @Test
    void anEmptyIndexIsAnIndexWithNoBooksNotAnUnavailableOne() throws Exception {
        assertEquals(0, reader.search(query("time", null, null, null, null, null)).total());
        assertTrue(reader.findBook(1).isEmpty());
        FilterValues filters = reader.filterValues();
        assertEquals(0, filters.totalBooks());
        assertEquals(null, filters.indexUpdatedAt());
    }
}
