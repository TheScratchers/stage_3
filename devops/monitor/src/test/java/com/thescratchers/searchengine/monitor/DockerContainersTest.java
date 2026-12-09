package com.thescratchers.searchengine.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerContainersTest {

    @TempDir
    Path dir;

    @Test
    void parsesTheContainerListOfTheEngineApi() {
        String json = """
                [{"Id":"%s","Names":["/ts-a-n1-w1-worker-1"],"Image":"thescratchers/worker:latest",
                  "Labels":{"com.docker.compose.service":"worker"}},
                 {"Id":"%s","Names":["/ts-monitor-n1"]},
                 {"Id":"%s","Names":[]}]
                """.formatted(FakeProc.CONTAINER_A, FakeProc.CONTAINER_B, "c".repeat(64));
        assertEquals(Map.of(FakeProc.CONTAINER_A, "ts-a-n1-w1-worker-1", FakeProc.CONTAINER_B, "ts-monitor-n1"),
                DockerContainers.parseContainerList(json));
    }

    @Test
    void withoutTheSocketAContainerIsNamedByItsShortId() {
        DockerContainers names = new DockerContainers(dir.resolve("docker.sock"));
        assertEquals("aaaaaaaaaaaa", names.apply(FakeProc.CONTAINER_A));
    }
}
