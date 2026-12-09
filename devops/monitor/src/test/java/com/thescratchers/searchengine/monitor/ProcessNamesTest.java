package com.thescratchers.searchengine.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ProcessNamesTest {

    private static String name(String... args) {
        return ProcessNames.of(String.join("\0", args) + "\0", "comm");
    }

    @Test
    void theRolesOfAWorkerAreToldApartByTheirJar() {
        assertEquals("crawler", name("java", "-Xmx1g", "-jar", "/app/crawler-service.jar"));
        assertEquals("indexer", name("java", "-jar", "/app/indexer-service.jar"));
        assertEquals("search", name("/opt/java/openjdk/bin/java", "-Xmx1g", "-jar", "/app/search-engine-service.jar"));
        assertEquals("broker", name("java", "-Xmx512m", "-jar", "/app/broker.jar"));
        assertEquals("monitor", name("java", "-jar", "/app/node-monitor.jar", "--node", "n1"));
        assertEquals("other", name("java", "-jar", "/opt/other.jar"));
        assertEquals("java", name("java", "-version"));
    }

    @Test
    void supportingProcessesKeepTheirProgramName() {
        assertEquals("consul", name("consul", "agent", "-ui", "-client=0.0.0.0"));
        assertEquals("consul-template", name("/usr/local/bin/consul-template", "-template", "x"));
        assertEquals("worker-entrypoint.sh", name("bash", "/app/worker-entrypoint.sh"));
        assertEquals("sed", name("sed", "-u", "s/^/[search] /"));
        assertEquals("sh", name("sh", "-c", "exec something"));
    }

    @Test
    void nginxIsNamedAfterItsRewrittenCommandLine() {
        assertEquals("nginx", ProcessNames.of("nginx: master process nginx -g daemon off;\0", "nginx"));
        assertEquals("nginx", ProcessNames.of("nginx: worker process\0", "nginx"));
    }

    @Test
    void anEmptyCommandLineFallsBackToTheCommandName() {
        assertEquals("kworker", ProcessNames.of("", "kworker"));
        assertEquals("unknown", ProcessNames.of("", ""));
    }
}
