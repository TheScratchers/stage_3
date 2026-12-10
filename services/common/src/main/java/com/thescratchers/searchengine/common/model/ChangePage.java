package com.thescratchers.searchengine.common.model;

import java.util.List;
import java.util.Objects;

/**
 * One page of {@code GET /index/changes} (documents/cluster.md, section 9.1).
 *
 * @param origin  the index origin the changes belong to
 * @param upTo    version the puller holds for this origin once it has applied the page. It covers
 *                skipped versions (superseded changes, or changes that lost a conflict)
 * @param changes changes in ascending version order
 */
public record ChangePage(String origin, long upTo, List<IndexChange> changes) {

    public ChangePage {
        Objects.requireNonNull(origin, "origin");
        changes = List.copyOf(changes);
    }
}
