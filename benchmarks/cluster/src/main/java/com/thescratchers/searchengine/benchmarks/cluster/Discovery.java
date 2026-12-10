package com.thescratchers.searchengine.benchmarks.cluster;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * Instances of one role of the running cluster, read from Consul (documents/cluster.md section 8): only
 * the instances whose readiness check passes, with the tag of the design under test.
 */
final class Discovery {

    private Discovery() {
    }

    /** Base URLs ({@code http://address:port}) of the passing instances, sorted; empty if Consul fails. */
    static List<String> instances(Http http, String consulUrl, String service, String tag) {
        Http.Response response = http.get(consulUrl + "/v1/health/service/" + service + "?passing=true&tag=" + tag);
        List<String> urls = new ArrayList<>();
        if (!response.ok()) {
            return urls;
        }
        for (JsonElement entry : JsonParser.parseString(response.body()).getAsJsonArray()) {
            JsonObject instance = entry.getAsJsonObject().getAsJsonObject("Service");
            urls.add("http://" + instance.get("Address").getAsString() + ":" + instance.get("Port").getAsInt());
        }
        urls.sort(null);
        return urls;
    }
}
