package com.thescratchers.searchengine.common.infrastructure;

import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HandlerType;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Request tracing of every role (documents/cluster.md, section 10).
 *
 * <ul>
 *   <li>Every response carries {@code X-Request-Id} (the incoming value, or a new UUID) and
 *       {@code X-Worker-Id}.</li>
 *   <li>Each route that performs a task ({@link TaskRoute}) writes the {@link TaskLog} line when it
 *       finishes, with the request id as {@code task_id}: {@code ok} below status 400,
 *       {@code failed} otherwise, or the outcome the handler set with {@link #outcome}.</li>
 * </ul>
 */
public final class RequestTracing {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String WORKER_ID_HEADER = "X-Worker-Id";

    private static final String REQUEST_ID = "tracing.request_id";
    private static final String STARTED = "tracing.started";
    private static final String OUTCOME = "tracing.outcome";
    /** An incoming id is reused only if it is short and printable, since it is logged. */
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    /** A route that performs a task, e.g. {@code POST /ingest/{book_id}} → {@code ingest}. */
    public record TaskRoute(HandlerType method, String path, String task) {
    }

    private RequestTracing() {
    }

    /** Installs the tracing on {@code app}; call it before the routes are registered. */
    public static void install(Javalin app, WorkerIdentity identity, TaskRoute... tasks) {
        TaskLog log = new TaskLog(identity);
        List<TaskRoute> routes = List.of(tasks);
        app.before(ctx -> {
            String incoming = ctx.header(REQUEST_ID_HEADER);
            String id = incoming != null && VALID_ID.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
            ctx.attribute(REQUEST_ID, id);
            ctx.attribute(STARTED, System.nanoTime());
            ctx.header(REQUEST_ID_HEADER, id);
            ctx.header(WORKER_ID_HEADER, identity.workerId());
        });
        app.after(ctx -> {
            String task = taskOf(ctx, routes);
            if (task != null) {
                long started = ctx.<Long>attribute(STARTED);
                log.completed(task, requestId(ctx), bookId(ctx), outcomeOf(ctx), (System.nanoTime() - started) / 1_000_000);
            }
        });
    }

    /** Id of the current request; a handler passes it on as the {@code task_id} of its work. */
    public static String requestId(Context ctx) {
        String id = ctx.attribute(REQUEST_ID);
        return id != null ? id : UUID.randomUUID().toString();
    }

    /** Overrides the outcome logged for the current request, e.g. {@link TaskLog#DUPLICATE}. */
    public static void outcome(Context ctx, String outcome) {
        ctx.attribute(OUTCOME, outcome);
    }

    private static String taskOf(Context ctx, List<TaskRoute> routes) {
        String path;
        try {
            path = ctx.endpointHandlerPath();
        } catch (RuntimeException e) {
            return null; // no route matched
        }
        for (TaskRoute route : routes) {
            if (route.method() == ctx.method() && route.path().equals(path)) {
                return route.task();
            }
        }
        return null;
    }

    private static String outcomeOf(Context ctx) {
        if (ctx.status().getCode() >= 400) {
            return TaskLog.FAILED;
        }
        String outcome = ctx.attribute(OUTCOME);
        return outcome != null ? outcome : TaskLog.OK;
    }

    private static Integer bookId(Context ctx) {
        try {
            return Integer.valueOf(ctx.pathParam("book_id"));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
