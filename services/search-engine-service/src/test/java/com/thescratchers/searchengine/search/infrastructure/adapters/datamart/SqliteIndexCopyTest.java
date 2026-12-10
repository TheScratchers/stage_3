package com.thescratchers.searchengine.search.infrastructure.adapters.datamart;

import com.thescratchers.searchengine.common.infrastructure.Sqlite;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.SearchHit;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteIndexCopyTest {

    private static final String A = "n1-w1:aaaa";
    private static final String B = "n2-w1:bbbb";

    @TempDir
    Path dir;

    @Test
    void aNewCopyIsEmptyButReadable() throws Exception {
        Path db = dir.resolve("datamarts/search-copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);

        assertEquals(Map.of(), copy.versions());
        assertEquals(0, new SqliteDatamartReader(db).filterValues().totalBooks());
    }

    @Test
    void storedUpsertsAreSearchableThroughTheDatamartReader() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);

        int stored = copy.apply(page(A, 2,
                upsert(1, 1, "2026-12-10T10:00:01Z", "Pride", Map.of("pride", 50, "prejudice", 8)),
                upsert(2, 2, "2026-12-10T10:00:02Z", "Emma", Map.of("pride", 3))));

        SqliteDatamartReader reader = new SqliteDatamartReader(db);
        List<Integer> hits = reader.search(query("pride")).hits().stream().map(hit -> hit.book().bookId()).toList();
        assertEquals(2, stored);
        assertEquals(List.of(1, 2), hits);
        assertEquals(Optional.of(new BookDetails(book(1, "Pride"), "2026-12-10T10:00:01Z")), reader.findBook(1));
        assertEquals("2026-12-10T10:00:02Z", reader.filterValues().indexUpdatedAt());
        assertEquals(Map.of(A, 2L), copy.versions());
    }

    @Test
    void aReindexedBookKeepsOnlyItsNewPostings() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);
        copy.apply(page(A, 1, upsert(1, 1, "2026-12-10T10:00:01Z", "Old", Map.of("old", 1, "kept", 1))));

        copy.apply(page(A, 2, upsert(2, 1, "2026-12-10T10:00:02Z", "New", Map.of("kept", 4))));

        SqliteDatamartReader reader = new SqliteDatamartReader(db);
        assertEquals(0, reader.search(query("old")).total());
        assertEquals(List.of(new SearchHit(book(1, "New"), 4)), reader.search(query("kept")).hits());
    }

    @Test
    void aTombstoneRemovesTheBookAndItsPostings() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);
        copy.apply(page(A, 1, upsert(1, 1, "2026-12-10T10:00:01Z", "Pride", Map.of("pride", 50))));

        int stored = copy.apply(page(A, 2, delete(2, 1, "2026-12-10T10:00:02Z")));

        SqliteDatamartReader reader = new SqliteDatamartReader(db);
        assertEquals(1, stored);
        assertEquals(Optional.empty(), reader.findBook(1));
        assertEquals(0, reader.search(query("pride")).total());
        assertEquals(List.of("1|n1-w1:aaaa|2|delete|2026-12-10T10:00:02Z"), rows(db, "index_changes"));
    }

    @Test
    void aLosingChangeIsSkippedButStillAdvancesItsOrigin() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);
        copy.apply(page(B, 1, upsert(1, 1, "2026-12-10T10:00:05Z", "Pride", Map.of("pride", 50))));

        int stored = copy.apply(page(A, 7, delete(7, 1, "2026-12-10T10:00:04Z")));

        assertEquals(0, stored);
        assertTrue(new SqliteDatamartReader(db).findBook(1).isPresent());
        assertEquals(Map.of(A, 7L, B, 1L), copy.versions());
    }

    @Test
    void upToCoversVersionsThatThePageSkips() throws Exception {
        SqliteIndexCopy copy = new SqliteIndexCopy(dir.resolve("copy.db"));

        copy.apply(page(A, 9,
                upsert(3, 1, "2026-12-10T10:00:01Z", "One", Map.of("one", 1)),
                upsert(6, 2, "2026-12-10T10:00:02Z", "Two", Map.of("two", 1))));

        assertEquals(Map.of(A, 9L), copy.versions());
    }

    @Test
    void applyingAPageTwiceChangesNothing() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);
        ChangePage page = page(A, 2,
                upsert(1, 1, "2026-12-10T10:00:01Z", "One", Map.of("one", 1)),
                delete(2, 5, "2026-12-10T10:00:02Z"));
        copy.apply(page);
        List<String> before = dump(db);

        assertEquals(0, copy.apply(page));
        assertEquals(before, dump(db));
    }

    @Test
    void aMalformedPageAppliesNothing() throws Exception {
        Path db = dir.resolve("copy.db");
        SqliteIndexCopy copy = new SqliteIndexCopy(db);
        ChangePage bad = page(A, 2,
                upsert(1, 1, "2026-12-10T10:00:01Z", "One", Map.of("one", 1)),
                upsert(2, 2, "yesterday", "Two", Map.of("two", 1)));

        assertThrows(IllegalArgumentException.class, () -> copy.apply(bad));
        assertEquals(Map.of(), copy.versions());
        assertEquals(List.of(), rows(db, "books"));
    }

    @Test
    void aReopenedCopyKeepsWhatItHad() throws Exception {
        Path db = dir.resolve("copy.db");
        new SqliteIndexCopy(db).apply(page(A, 1, upsert(1, 1, "2026-12-10T10:00:01Z", "One", Map.of("one", 1))));

        SqliteIndexCopy reopened = new SqliteIndexCopy(db);

        assertEquals(Map.of(A, 1L), reopened.versions());
        assertTrue(new SqliteDatamartReader(db).findBook(1).isPresent());
    }

    /**
     * Two origins change the same books: an upsert against an earlier delete (book 2), a delete
     * against a later upsert (3), equal times (4, the greater origin B wins) and a delete against an
     * earlier upsert (6). Copies that pull the origins in a different order and page size end
     * identical, and so does a third copy filled only from another copy, as when the origins are down.
     */
    @Test
    void copiesConvergeWhateverOrderTheyPullIn() throws Exception {
        List<IndexChange> fromA = List.of(
                upsert(1, 1, "2026-12-10T10:00:01Z", "One", Map.of("one", 1)),
                upsert(2, 2, "2026-12-10T10:00:05Z", "Two (A)", Map.of("two", 2)),
                delete(3, 3, "2026-12-10T10:00:03Z"),
                upsert(4, 4, "2026-12-10T10:00:04Z", "Four (A)", Map.of("four", 4)),
                upsert(5, 6, "2026-12-10T10:00:02Z", "Six (A)", Map.of("six", 6)),
                upsert(6, 5, "2026-12-10T10:00:06Z", "Five", Map.of("five", 5)));
        List<IndexChange> fromB = List.of(
                delete(1, 2, "2026-12-10T10:00:02Z"),
                upsert(2, 3, "2026-12-10T10:00:04Z", "Three (B)", Map.of("three", 3)),
                upsert(3, 4, "2026-12-10T10:00:04Z", "Four (B)", Map.of("four", 5)),
                delete(4, 6, "2026-12-10T10:00:07Z"));

        Path first = dir.resolve("first.db");
        SqliteIndexCopy aThenB = new SqliteIndexCopy(first);
        aThenB.apply(new ChangePage(A, 6, fromA));
        aThenB.apply(new ChangePage(B, 4, fromB));

        Path second = dir.resolve("second.db");
        SqliteIndexCopy bThenAInSmallPages = new SqliteIndexCopy(second);
        for (IndexChange change : fromB) {
            bThenAInSmallPages.apply(page(B, change.indexVersion(), change));
        }
        for (int i = 0; i < fromA.size(); i += 4) {
            List<IndexChange> changes = fromA.subList(i, Math.min(i + 4, fromA.size()));
            bThenAInSmallPages.apply(new ChangePage(A, changes.get(changes.size() - 1).indexVersion(), changes));
        }

        Path third = dir.resolve("third.db");
        SqliteIndexCopy fromAnotherCopy = new SqliteIndexCopy(third);
        for (String origin : aThenB.versions().keySet()) {
            long after = 0;
            Optional<ChangePage> next;
            while ((next = aThenB.feed().changesAfter(origin, after, 2)).isPresent() && next.get().upTo() > after) {
                fromAnotherCopy.apply(next.get());
                after = next.get().upTo();
            }
        }

        assertEquals(dump(first), dump(second));
        assertEquals(dump(first), dump(third));
        assertEquals(List.of("1|One|2026-12-10T10:00:01Z", "2|Two (A)|2026-12-10T10:00:05Z",
                        "3|Three (B)|2026-12-10T10:00:04Z", "4|Four (B)|2026-12-10T10:00:04Z",
                        "5|Five|2026-12-10T10:00:06Z"),
                rows(first, "books").stream().map(SqliteIndexCopyTest::bookIdTitleTime).toList());
        assertEquals(List.of("last_update|2026-12-10T10:00:07Z"), rows(first, "index_meta"));
        assertEquals(Map.of(A, 6L, B, 4L), fromAnotherCopy.versions());
    }

    private static SearchQuery query(String q) throws Exception {
        return SearchQuery.parse(q, null, null, null, null, null);
    }

    private static ChangePage page(String origin, long upTo, IndexChange... changes) {
        return new ChangePage(origin, upTo, List.of(changes));
    }

    private static IndexChange upsert(long version, int bookId, String indexedAt, String title,
                                      Map<String, Integer> postings) {
        return new IndexChange(version, ChangeType.UPSERT, indexedAt, book(bookId, title), postings);
    }

    private static IndexChange delete(long version, int bookId, String indexedAt) {
        return IndexChange.delete(version, indexedAt, bookId);
    }

    private static BookRecord book(int bookId, String title) {
        return new BookRecord(bookId, title, "Author", "en", 2000);
    }

    private static String bookIdTitleTime(String row) {
        String[] columns = row.split("\\|");
        return columns[0] + "|" + columns[1] + "|" + columns[5];
    }

    /** Every row of every table the copy writes, in a stable order. */
    private static List<String> dump(Path db) throws Exception {
        List<String> all = new ArrayList<>();
        for (String table : List.of("books", "postings", "index_meta", "index_origins", "index_changes")) {
            all.add("-- " + table);
            all.addAll(rows(db, table));
        }
        return all;
    }

    private static List<String> rows(Path db, String table) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection conn = Sqlite.openReadOnly(db);
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT * FROM " + table + " ORDER BY 1, 2")) {
            ResultSetMetaData meta = rs.getMetaData();
            while (rs.next()) {
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    columns.add(String.valueOf(rs.getObject(i)));
                }
                rows.add(String.join("|", columns));
            }
        }
        return rows;
    }
}
