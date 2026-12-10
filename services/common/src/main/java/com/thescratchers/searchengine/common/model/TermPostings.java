package com.thescratchers.searchengine.common.model;

import java.util.Arrays;
import java.util.OptionalInt;
import java.util.function.IntPredicate;

/**
 * Value of the {@code postings} map of the Design B index (documents/cluster.md, section 9.2): for one
 * term, the frequency of the term in each stored generation of each book. Entry {@code i} is
 * ({@code bookIds[i]}, {@code generations[i]}, {@code frequencies[i]}).
 *
 * <p>Parallel arrays rather than nested maps: Hazelcast serializes them as compact arrays without
 * configuration. Immutable by convention: every change returns a new value.
 */
public record TermPostings(int[] bookIds, long[] generations, int[] frequencies) {

    public static final TermPostings EMPTY = new TermPostings(new int[0], new long[0], new int[0]);

    public int size() {
        return bookIds.length;
    }

    public boolean isEmpty() {
        return bookIds.length == 0;
    }

    /** The frequency of the term in {@code generation} of {@code bookId}, if stored. */
    public OptionalInt frequency(int bookId, long generation) {
        for (int i = 0; i < bookIds.length; i++) {
            if (bookIds[i] == bookId && generations[i] == generation) {
                return OptionalInt.of(frequencies[i]);
            }
        }
        return OptionalInt.empty();
    }

    /** These postings with ({@code bookId}, {@code generation}) set to {@code frequency}. */
    public TermPostings with(int bookId, long generation, int frequency) {
        TermPostings rest = without(i -> bookIds[i] == bookId && generations[i] == generation);
        int n = rest.size();
        int[] books = Arrays.copyOf(rest.bookIds, n + 1);
        long[] gens = Arrays.copyOf(rest.generations, n + 1);
        int[] freqs = Arrays.copyOf(rest.frequencies, n + 1);
        books[n] = bookId;
        gens[n] = generation;
        freqs[n] = frequency;
        return new TermPostings(books, gens, freqs);
    }

    /** These postings without any generation of {@code bookId} other than {@code keep}. */
    public TermPostings keepOnly(int bookId, long keep) {
        return without(i -> bookIds[i] == bookId && generations[i] != keep);
    }

    private TermPostings without(IntPredicate removed) {
        int n = 0;
        int[] books = new int[bookIds.length];
        long[] gens = new long[bookIds.length];
        int[] freqs = new int[bookIds.length];
        for (int i = 0; i < bookIds.length; i++) {
            if (!removed.test(i)) {
                books[n] = bookIds[i];
                gens[n] = generations[i];
                freqs[n++] = frequencies[i];
            }
        }
        return n == bookIds.length ? this
                : new TermPostings(Arrays.copyOf(books, n), Arrays.copyOf(gens, n), Arrays.copyOf(freqs, n));
    }
}
