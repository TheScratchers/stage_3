package com.thescratchers.searchengine.search.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.search.architecture.domain.IndexUnavailableException;
import com.thescratchers.searchengine.search.architecture.model.BookDetails;
import com.thescratchers.searchengine.search.architecture.model.FilterValues;
import com.thescratchers.searchengine.search.architecture.model.SearchPage;
import com.thescratchers.searchengine.search.architecture.model.SearchQuery;
import com.thescratchers.searchengine.search.architecture.ports.IndexReader;

import java.util.Optional;

/**
 * Search use cases: run a validated query, look up a book and list the available filter values.
 * Queries go straight to the {@link IndexReader} port; filter values are served through the
 * {@link FilterValuesCache}, which index events keep fresh.
 */
public final class SearchService {

    private final IndexReader index;
    private final FilterValuesCache filterValues;

    public SearchService(IndexReader index, FilterValuesCache filterValues) {
        this.index = index;
        this.filterValues = filterValues;
    }

    /** Runs {@code query} against the published index. */
    public SearchPage search(SearchQuery query) throws IndexUnavailableException, StorageException {
        return index.search(query);
    }

    /** Returns the metadata of an indexed book, or empty if it is not indexed. */
    public Optional<BookDetails> findBook(int bookId) throws IndexUnavailableException, StorageException {
        return index.findBook(bookId);
    }

    /** Returns the languages and years present in the index. */
    public FilterValues filterValues() throws IndexUnavailableException, StorageException {
        return filterValues.get();
    }
}
