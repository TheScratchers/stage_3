package com.thescratchers.searchengine.common.model;

/**
 * Value of the {@code books} map of the Design B index (documents/cluster.md, section 9.2): the
 * metadata of an indexed book and the generation of its postings that is visible. Putting this entry
 * is the commit of an update.
 *
 * @param bookId     Project Gutenberg id, also the key of the entry
 * @param title      see {@link BookRecord}
 * @param author     see {@link BookRecord}, or {@code null}
 * @param language   see {@link BookRecord}, or {@code null}
 * @param year       see {@link BookRecord}, or {@code null}
 * @param indexedAt  when the update was committed, in epoch milliseconds
 * @param generation the generation of the postings of this update, unique in the cluster
 */
public record IndexedBook(int bookId, String title, String author, String language, Integer year,
                          long indexedAt, long generation) {

    public static IndexedBook of(BookRecord book, long indexedAt, long generation) {
        return new IndexedBook(book.bookId(), book.title(), book.author(), book.language(), book.year(),
                indexedAt, generation);
    }

    public BookRecord record() {
        return new BookRecord(bookId, title, author, language, year);
    }
}
