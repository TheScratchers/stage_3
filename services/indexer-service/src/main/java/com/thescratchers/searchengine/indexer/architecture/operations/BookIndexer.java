package com.thescratchers.searchengine.indexer.architecture.operations;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.domain.TextTokenizer;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.indexer.architecture.domain.HeaderParser;
import com.thescratchers.searchengine.indexer.architecture.model.BookContent;
import com.thescratchers.searchengine.indexer.architecture.model.BookFiles;
import com.thescratchers.searchengine.indexer.architecture.model.IndexResult;
import com.thescratchers.searchengine.indexer.architecture.model.IndexVersion;
import com.thescratchers.searchengine.indexer.architecture.model.ParsedHeader;
import com.thescratchers.searchengine.indexer.architecture.ports.DocumentReader;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Indexes one book: reads it through the {@link DocumentReader} port, parses its header, counts the
 * terms of its body and stores both in the {@link IndexStore} in a single atomic write.
 *
 * <p>The caller supplies where the book is stored (from the ingestion event or the ingestion log);
 * this class never builds storage paths itself. It keeps no mutable state, so one instance can be
 * used by several threads.
 */
public final class BookIndexer {

    private static final Logger LOG = LoggerFactory.getLogger(BookIndexer.class);

    private final DocumentReader documents;
    private final IndexStore index;

    /** Creates an indexer that reads books from {@code documents} and writes them to {@code index}. */
    public BookIndexer(DocumentReader documents, IndexStore index) {
        this.documents = documents;
        this.index = index;
    }

    /**
     * Indexes a book, replacing any previous version of it in the index.
     *
     * @param files where the header and body of the book are stored
     * @return the number of distinct terms and tokens indexed
     * @throws IOException      if the book is missing or cannot be read
     * @throws StorageException if the index write fails (nothing of the book is stored)
     */
    public IndexResult index(BookFiles files) throws IOException, StorageException {
        BookContent content = documents.read(files);
        ParsedHeader header = HeaderParser.parse(content.header());
        List<String> tokens = TextTokenizer.tokenize(content.body());
        Map<String, Integer> frequencies = new HashMap<>();
        for (String token : tokens) {
            frequencies.merge(token, 1, Integer::sum);
        }

        int bookId = files.bookId();
        Optional<IndexVersion> version = index.indexBook(
                new BookRecord(bookId, header.title(), header.author(), header.language(), header.year()), frequencies);

        IndexResult result = new IndexResult(bookId, frequencies.size(), tokens.size(), version.orElse(null));
        LOG.info("Indexed book {} ({} distinct terms, {} tokens)", bookId, result.distinctTerms(), result.totalTokens());
        return result;
    }
}
