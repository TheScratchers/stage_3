package com.thescratchers.searchengine.indexer.infrastructure.adapters.hazelcast;

import com.hazelcast.aggregation.Aggregators;
import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.HazelcastInstanceAware;
import com.hazelcast.flakeidgen.FlakeIdGenerator;
import com.hazelcast.map.EntryProcessor;
import com.hazelcast.map.IMap;
import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.infrastructure.HazelcastIndex;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.IndexedBook;
import com.thescratchers.searchengine.common.model.TermPostings;
import com.thescratchers.searchengine.indexer.architecture.model.IndexVersion;
import com.thescratchers.searchengine.indexer.architecture.ports.IndexStore;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * {@link IndexStore} adapter over the distributed index of Design B (documents/cluster.md, section
 * 9.2): the {@link HazelcastIndex} maps, partitioned over the members with synchronous backups.
 *
 * <p>An update holds the Hazelcast lock of the {@code book_id} in {@code books} (DECISIONS #6: the
 * same book may reach two indexers) and runs the three steps of section 9.2 with a new generation
 * from a {@link FlakeIdGenerator}, unique in the cluster: a generation derived from the current one
 * could be the one an indexer that died before its commit left behind. Every change to
 * {@code postings} is an {@link EntryProcessor}, atomic per term, because other books share the
 * term. Readers do not take the lock; they follow {@link HazelcastIndex#read}.
 *
 * <p>Design B numbers no changes, so {@link #indexBook} returns no version (DECISIONS #7), and the
 * index lives in memory only: {@link #lastUpdate} is the newest {@code indexed_at} of the books, so
 * unlike Design A it does not move when a book is removed.
 */
public final class HazelcastIndexStore implements IndexStore {

    static final String GENERATIONS = "index-generations";
    /** Generation that {@link KeepGeneration} keeps when a book is removed: none. */
    private static final long NO_GENERATION = -1;

    private final HazelcastInstance hazelcast;
    private final IMap<Integer, IndexedBook> books;
    private final IMap<String, TermPostings> postings;
    private final IMap<Integer, String[]> bookTerms;
    private final FlakeIdGenerator generations;

    public HazelcastIndexStore(HazelcastInstance hazelcast) {
        this.hazelcast = hazelcast;
        this.books = HazelcastIndex.books(hazelcast);
        this.postings = HazelcastIndex.postings(hazelcast);
        this.bookTerms = HazelcastIndex.bookTerms(hazelcast);
        this.generations = hazelcast.getFlakeIdGenerator(GENERATIONS);
    }

    /**
     * Stores a book with a new generation of postings: (1) its terms are added to
     * {@code book_terms} and its postings written next to the current ones, (2) the {@code books}
     * entry with the new generation is put, which commits the update once its backups have it, and
     * (3) every other generation of the book is removed and {@code book_terms} keeps only the new
     * terms. An indexer that dies before (2) leaves nothing visible, and (3) of the next update of
     * the book removes what it left.
     */
    @Override
    public Optional<IndexVersion> indexBook(BookRecord book, Map<String, Integer> termFrequencies)
            throws StorageException {
        int bookId = book.bookId();
        return locked(bookId, "index book " + bookId, () -> {
            long generation = generations.newId();
            Set<String> terms = new HashSet<>(termFrequencies.keySet());
            Set<String> held = new HashSet<>(terms);
            held.addAll(Arrays.asList(bookTerms.getOrDefault(bookId, new String[0])));
            bookTerms.set(bookId, held.toArray(String[]::new));
            addPostings(bookId, generation, termFrequencies);

            books.set(bookId, IndexedBook.of(book, Instant.now().toEpochMilli(), generation));

            removePostings(bookId, generation, held);
            bookTerms.set(bookId, terms.toArray(String[]::new));
            return Optional.empty();
        });
    }

    /**
     * Removes a book if its {@code indexed_at} is strictly before {@code cutoff} (milliseconds), under
     * the lock of the book, so a concurrent {@link #indexBook} is either removed or kept whole.
     * Removing the {@code books} entry commits the removal; the postings and {@code book_terms} go
     * next.
     */
    @Override
    public boolean deleteBookIndexedBefore(int bookId, Instant cutoff) throws StorageException {
        return locked(bookId, "remove book " + bookId, () -> {
            IndexedBook current = books.get(bookId);
            if (current == null || current.indexedAt() >= cutoff.toEpochMilli()) {
                return false;
            }
            books.delete(bookId);
            String[] terms = bookTerms.get(bookId);
            if (terms != null) {
                removePostings(bookId, NO_GENERATION, Set.of(terms));
            }
            bookTerms.delete(bookId);
            return true;
        });
    }

    @Override
    public List<Integer> bookIds() throws StorageException {
        return call("list the books", () -> books.keySet().stream().sorted().toList());
    }

    @Override
    public int countBooks() throws StorageException {
        return call("count the books", books::size);
    }

    @Override
    public Optional<String> lastUpdate() throws StorageException {
        return call("read the last update", () -> {
            Long newest = books.aggregate(Aggregators.longMax("indexedAt"));
            return newest == null || newest == Long.MIN_VALUE ? Optional.<String>empty()
                    : Optional.of(Instant.ofEpochMilli(newest).toString());
        });
    }

    /** The memory cost of the entries the members own in the index maps, backups excluded. */
    @Override
    public long sizeBytes() throws StorageException {
        return call("measure the index", () -> {
            long total = 0;
            for (Future<Long> owned : hazelcast.getExecutorService("index-size")
                    .submitToAllMembers(new OwnedBytes()).values()) {
                total += owned.get();
            }
            return total;
        });
    }

    /**
     * Writes the postings of one generation, one processor per partition so each carries only the
     * frequencies of the terms it owns (a single processor for every key would be copied with each
     * partition's backup).
     */
    private void addPostings(int bookId, long generation, Map<String, Integer> termFrequencies) {
        Map<Integer, Map<String, Integer>> byPartition = new HashMap<>();
        for (Map.Entry<String, Integer> entry : termFrequencies.entrySet()) {
            int partition = hazelcast.getPartitionService().getPartition(entry.getKey()).getPartitionId();
            byPartition.computeIfAbsent(partition, p -> new HashMap<>()).put(entry.getKey(), entry.getValue());
        }
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (Map<String, Integer> group : byPartition.values()) {
            pending.add(postings.submitToKeys(group.keySet(), new AddPostings(bookId, generation, group))
                    .toCompletableFuture());
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).join();
    }

    private void removePostings(int bookId, long keep, Set<String> terms) {
        if (!terms.isEmpty()) {
            postings.executeOnKeys(terms, new KeepGeneration(bookId, keep));
        }
    }

    private <T> T locked(int bookId, String action, HazelcastCall<T> body) throws StorageException {
        return call(action, () -> {
            books.lock(bookId);
            try {
                return body.run();
            } finally {
                books.unlock(bookId);
            }
        });
    }

    /**
     * Runs {@code body}, reporting what Hazelcast throws when the cluster cannot serve it (including
     * {@code HazelcastInstanceNotActiveException}, an {@link IllegalStateException}) as the
     * {@link StorageException} of the port. Other runtime exceptions are bugs and propagate.
     */
    private static <T> T call(String action, HazelcastCall<T> body) throws StorageException {
        try {
            return body.run();
        } catch (CompletionException | ExecutionException e) {
            throw new StorageException("Could not " + action + " in the Hazelcast index", e.getCause());
        } catch (HazelcastException | IllegalStateException e) {
            throw new StorageException("Could not " + action + " in the Hazelcast index", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageException("Interrupted while trying to " + action, e);
        }
    }

    @FunctionalInterface
    private interface HazelcastCall<T> {
        T run() throws InterruptedException, ExecutionException;
    }

    /** Sets the frequency of each term of a partition in one generation of a book. */
    record AddPostings(int bookId, long generation, Map<String, Integer> frequencies)
            implements EntryProcessor<String, TermPostings, Void> {
        @Override
        public Void process(Map.Entry<String, TermPostings> entry) {
            TermPostings current = entry.getValue() == null ? TermPostings.EMPTY : entry.getValue();
            entry.setValue(current.with(bookId, generation, frequencies.get(entry.getKey())));
            return null;
        }
    }

    /** Removes every generation of a book but {@code keep}; a term left without postings is removed. */
    record KeepGeneration(int bookId, long keep) implements EntryProcessor<String, TermPostings, Void> {
        @Override
        public Void process(Map.Entry<String, TermPostings> entry) {
            TermPostings value = entry.getValue();
            if (value != null) {
                TermPostings kept = value.keepOnly(bookId, keep);
                if (kept != value) {
                    entry.setValue(kept.isEmpty() ? null : kept);
                }
            }
            return null;
        }
    }

    /** Runs on every member: the memory its own entries of the index maps take. */
    static final class OwnedBytes implements Callable<Long>, HazelcastInstanceAware, java.io.Serializable {
        private transient HazelcastInstance member;

        @Override
        public void setHazelcastInstance(HazelcastInstance hazelcastInstance) {
            this.member = hazelcastInstance;
        }

        @Override
        public Long call() {
            long total = 0;
            for (String map : HazelcastIndex.MAPS) {
                total += member.getMap(map).getLocalMapStats().getOwnedEntryMemoryCost();
            }
            return total;
        }
    }
}
