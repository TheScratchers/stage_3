package com.thescratchers.searchengine.common.model;

import com.google.gson.annotations.SerializedName;

import java.util.Locale;

/** Kind of change of a book in a Design A index origin (documents/cluster.md, section 9.1). */
public enum ChangeType {

    /** The book was indexed (or re-indexed): the change carries its metadata and postings. */
    @SerializedName("upsert")
    UPSERT,

    /** The book was removed: the change is a tombstone that carries only its id. */
    @SerializedName("delete")
    DELETE;

    /** Value stored in the database and sent in {@code GET /index/changes}. */
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses {@link #wireName()}. */
    public static ChangeType fromWireName(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
