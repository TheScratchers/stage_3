package com.thescratchers.searchengine.search.architecture.ports;

import com.thescratchers.searchengine.common.domain.StorageException;
import com.thescratchers.searchengine.common.model.ChangePage;

import java.util.Map;

/**
 * The complete Design A index copy of a search instance, which it fills by pulling the change feeds
 * of its peers (documents/cluster.md, section 9.1). The copy is also what {@link IndexReader} reads.
 */
public interface IndexCopy {

    /** Returns the version applied for each origin the copy holds, ordered by origin. */
    Map<String, Long> versions() throws StorageException;

    /**
     * Applies one page of an origin in a single transaction: every change that wins its conflict is
     * stored, and the version held for the origin moves to {@link ChangePage#upTo()}, even when
     * changes lost. Changes the copy already covers for that origin are skipped, so applying a page
     * twice changes nothing.
     *
     * @return the number of changes stored (0 if the searchable index did not change)
     * @throws IllegalArgumentException if a change is malformed; nothing is applied then
     */
    int apply(ChangePage page) throws StorageException;
}
