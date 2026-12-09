package com.thescratchers.searchengine.common.infrastructure;

import java.util.Objects;

/**
 * Answer of a readiness check ({@code GET /ready}, documents/cluster.md section 6.2): whether the
 * instance can do its work right now and, when it cannot, why.
 *
 * @param ready  {@code true} when the instance can serve requests
 * @param reason why it is not ready; empty when it is
 */
public record Readiness(boolean ready, String reason) {

    private static final Readiness READY = new Readiness(true, "");

    public Readiness {
        Objects.requireNonNull(reason, "reason");
    }

    public static Readiness ok() {
        return READY;
    }

    public static Readiness notReady(String reason) {
        return new Readiness(false, reason);
    }

    /** One condition of an instance's readiness. A check must be quick and must not throw. */
    @FunctionalInterface
    public interface Check {

        Readiness check();

        /** A check that is always ready, for instances without dependencies to check. */
        static Check alwaysReady() {
            return Readiness::ok;
        }

        /** Ready when every check is; otherwise the answer of the first one that is not. */
        static Check all(Check... checks) {
            return () -> {
                for (Check check : checks) {
                    Readiness result;
                    try {
                        result = check.check();
                    } catch (RuntimeException e) {
                        result = notReady("readiness check failed: " + e.getMessage());
                    }
                    if (!result.ready()) {
                        return result;
                    }
                }
                return ok();
            };
        }
    }
}
