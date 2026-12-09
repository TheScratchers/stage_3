package com.thescratchers.searchengine.common.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Writes one line per completed task (documents/cluster.md, section 10), the evidence of the
 * node-by-task matrix:
 * {@code task=<ingest|index|search> task_id=<id> book_id=<id or -> worker=<WORKER_ID> node=<NODE_NAME> outcome=<ok|failed|duplicate> ms=<elapsed>}.
 */
public final class TaskLog {

    public static final String INGEST = "ingest";
    public static final String INDEX = "index";
    public static final String SEARCH = "search";

    public static final String OK = "ok";
    public static final String FAILED = "failed";
    public static final String DUPLICATE = "duplicate";

    private static final Logger LOG = LoggerFactory.getLogger("task");

    private final WorkerIdentity identity;

    public TaskLog(WorkerIdentity identity) {
        this.identity = Objects.requireNonNull(identity, "identity");
    }

    /** Logs a completed task; {@code bookId} is {@code null} for a task without a book. */
    public void completed(String task, String taskId, Integer bookId, String outcome, long ms) {
        LOG.info(line(task, taskId, bookId, outcome, ms));
    }

    /** The line {@link #completed} logs. */
    public String line(String task, String taskId, Integer bookId, String outcome, long ms) {
        return "task=" + task
                + " task_id=" + (taskId == null || taskId.isBlank() ? "-" : taskId)
                + " book_id=" + (bookId == null ? "-" : bookId)
                + " worker=" + identity.workerId()
                + " node=" + identity.nodeName()
                + " outcome=" + outcome
                + " ms=" + ms;
    }
}
