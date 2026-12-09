package com.thescratchers.searchengine.monitor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Names of the node's containers by id, read from the Docker Engine API on its Unix socket
 * ({@code GET /containers/json}). The list is read again whenever an unknown id appears, as happens
 * when a container is started or restarted during a run. Without the socket, a container is named
 * by the first 12 characters of its id, as {@code docker ps} shows it.
 */
final class DockerContainers implements Function<String, String> {

    private final Path socket;
    private final Map<String, String> names = new HashMap<>();

    DockerContainers(Path socket) {
        this.socket = socket;
    }

    @Override
    public synchronized String apply(String containerId) {
        String name = names.get(containerId);
        if (name == null) {
            refresh();
            name = names.computeIfAbsent(containerId, id -> id.substring(0, 12));
        }
        return name;
    }

    private void refresh() {
        if (!Files.exists(socket)) {
            return;
        }
        try {
            names.putAll(parseContainerList(get("/containers/json")));
        } catch (IOException | RuntimeException e) {
            System.err.println("[monitor] cannot list containers on " + socket + ": " + e.getMessage());
        }
    }

    /**
     * Id → name of the containers in a {@code /containers/json} response. Docker returns each name
     * with a leading {@code '/'}, which is removed.
     */
    static Map<String, String> parseContainerList(String json) {
        Map<String, String> result = new HashMap<>();
        JsonArray containers = JsonParser.parseString(json).getAsJsonArray();
        for (JsonElement element : containers) {
            JsonObject container = element.getAsJsonObject();
            JsonArray list = container.getAsJsonArray("Names");
            if (list == null || list.isEmpty()) {
                continue;
            }
            String name = list.get(0).getAsString();
            result.put(container.get("Id").getAsString(), name.startsWith("/") ? name.substring(1) : name);
        }
        return result;
    }

    /** Body of an HTTP/1.0 GET on the socket; HTTP/1.0 makes Docker close the connection after it. */
    private String get(String path) throws IOException {
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            channel.write(ByteBuffer.wrap(("GET " + path + " HTTP/1.0\r\nHost: docker\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII)));
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            ByteBuffer buffer = ByteBuffer.allocate(16 * 1024);
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                response.write(buffer.array(), 0, buffer.limit());
                buffer.clear();
            }
            String text = response.toString(StandardCharsets.UTF_8);
            int body = text.indexOf("\r\n\r\n");
            if (!text.startsWith("HTTP/1.") || !text.substring(9, 12).equals("200") || body < 0) {
                throw new IOException("unexpected response: " + text.lines().findFirst().orElse(""));
            }
            return text.substring(body + 4);
        }
    }
}
