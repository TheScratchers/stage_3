package com.thescratchers.searchengine.benchmarks.cluster;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Query equivalence of the two designs on the same logical index state, checked before any speed
 * comparison (statement section 4.1, documents/cluster.md section 12).
 *
 * <p>{@code capture} sends every request of a case file ({@code corpus-search.json}) through the
 * gateway of one design and records the status and the answer; {@code compare} reports the requests
 * whose answers differ between two captures. The answer is compared whole (book ids, their order,
 * scores, totals, filter counts) except {@code indexed_at}, which is the time each design indexed the book.
 */
final class Equivalence {

    private Equivalence() {
    }

    /** Request name to {@code "<status> <answer without indexed_at>"}, in the order of the case file. */
    static Map<String, String> capture(Http http, String gateway, Path cases) throws IOException {
        JsonArray list = JsonParser.parseString(Files.readString(cases, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("cases");
        Map<String, String> answers = new LinkedHashMap<>();
        for (JsonElement element : list) {
            JsonObject item = element.getAsJsonObject();
            Http.Response response = http.get(gateway + item.get("path").getAsString());
            answers.put(item.get("name").getAsString(), response.status() + " " + canonical(response.body()));
        }
        return answers;
    }

    /** The body without any {@code indexed_at} field; a body that is not JSON is kept as it is. */
    static String canonical(String body) {
        try {
            JsonElement json = JsonParser.parseString(body);
            dropIndexedAt(json);
            return json.toString();
        } catch (JsonSyntaxException e) {
            return body;
        }
    }

    private static void dropIndexedAt(JsonElement json) {
        if (json.isJsonObject()) {
            json.getAsJsonObject().remove("indexed_at");
            json.getAsJsonObject().entrySet().forEach(entry -> dropIndexedAt(entry.getValue()));
        } else if (json.isJsonArray()) {
            json.getAsJsonArray().forEach(Equivalence::dropIndexedAt);
        }
    }

    /** Names of the requests missing from one capture or answered differently. */
    static List<String> differences(Map<String, String> a, Map<String, String> b) {
        List<String> names = new ArrayList<>();
        a.forEach((name, answer) -> {
            if (!answer.equals(b.get(name))) {
                names.add(name);
            }
        });
        b.keySet().stream().filter(name -> !a.containsKey(name)).forEach(names::add);
        return names;
    }

    /** One tab-separated line per request: name, then status and answer (names and JSON hold no tabs). */
    static void write(Map<String, String> answers, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        answers.forEach((name, answer) -> lines.add(name + "\t" + answer));
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    static Map<String, String> read(Path file) throws IOException {
        Map<String, String> answers = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            answers.put(line.substring(0, tab), line.substring(tab + 1));
        }
        return answers;
    }
}
