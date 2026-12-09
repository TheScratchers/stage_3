package com.thescratchers.searchengine.common.infrastructure;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Broker URL rules of {@code documents/cluster.md} section 7.5.
 *
 * <p>A publisher that runs inside an HTTP request must never block that request. With a
 * {@code failover:} URL the ActiveMQ client waits for a broker forever, so a publisher adds three
 * options of the failover transport to it:
 * <ul>
 *   <li>{@code timeout=3000}: a message send waits at most 3 s for a broker;</li>
 *   <li>{@code startupMaxReconnectAttempts=1}: opening a connection tries each broker of the list
 *       once and then fails ({@code timeout} does not cover opening a connection);</li>
 *   <li>{@code nested.connectionTimeout=3000}: a TCP connection to a node that does not answer
 *       (powered off, not refusing) gives up after 3 s instead of the default 30 s.</li>
 * </ul>
 * Consumers and subscribers keep the URL as given and keep reconnecting in the background.
 */
public final class BrokerUrls {

    /** Milliseconds a publisher waits for a broker before its send fails. */
    public static final int PUBLISH_TIMEOUT_MS = 3000;

    private static final Map<String, String> PUBLISHER_OPTIONS = new LinkedHashMap<>();

    static {
        PUBLISHER_OPTIONS.put("timeout", String.valueOf(PUBLISH_TIMEOUT_MS));
        PUBLISHER_OPTIONS.put("startupMaxReconnectAttempts", "1");
        PUBLISHER_OPTIONS.put("nested.connectionTimeout", String.valueOf(PUBLISH_TIMEOUT_MS));
    }

    private BrokerUrls() {
    }

    /**
     * Returns {@code brokerUrl} as a publisher must use it: a {@code failover:} URL gains the
     * publisher options that it does not set already; any other URL is returned unchanged.
     */
    public static String forPublisher(String brokerUrl) {
        if (!brokerUrl.startsWith("failover:")) {
            return brokerUrl;
        }
        StringBuilder url = new StringBuilder(brokerUrl);
        for (Map.Entry<String, String> option : PUBLISHER_OPTIONS.entrySet()) {
            // Options of the failover transport come after the closing parenthesis of the broker list.
            String options = url.substring(url.lastIndexOf(")") + 1);
            if (!Pattern.compile("[?&]" + Pattern.quote(option.getKey()) + "=").matcher(options).find()) {
                url.append(options.contains("?") ? '&' : '?').append(option.getKey()).append('=').append(option.getValue());
            }
        }
        return url.toString();
    }
}
