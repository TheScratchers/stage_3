package com.thescratchers.searchengine.search.architecture.ports;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.FilterValues;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;

import java.util.Optional;

/**
 * Read access of the Search Service to the published inverted index.
 *
 * <p>Each call must see one committed state of the index (a consistent snapshot), even while the
 * Indexer Service is writing. Implementations must be thread-safe.
 */
public interface IndexReader {

    /**
     * Returns the books that contain every query term and pass every filter, ordered by score (sum
     * of the term frequencies) descending and then by {@code book_id} ascending.
     *
     * @throws IndexUnavailableException if there is no published index yet
     */
    SearchPage search(SearchQuery query) throws IndexUnavailableException, StorageException;

    /**
     * Returns the metadata of an indexed book, or empty if no indexed book has this id.
     *
     * @throws IndexUnavailableException if there is no published index yet
     */
    Optional<BookDetails> findBook(int bookId) throws IndexUnavailableException, StorageException;

    /**
     * Returns the languages and release years present in the index, with their number of books.
     *
     * @throws IndexUnavailableException if there is no published index yet
     */
    FilterValues filterValues() throws IndexUnavailableException, StorageException;
}
