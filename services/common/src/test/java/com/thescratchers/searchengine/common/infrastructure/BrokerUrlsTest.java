package com.thescratchers.searchengine.common.infrastructure;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BrokerUrlsTest {

    private static final String PUBLISHER_OPTIONS =
            "timeout=3000&startupMaxReconnectAttempts=1&nested.connectionTimeout=3000";

    @Test
    void theClusterFailoverUrlGainsThePublisherOptions() {
        assertEquals("failover:(tcp://n1:61616,tcp://n2:61616)?randomize=false&priorityBackup=true&" + PUBLISHER_OPTIONS,
                BrokerUrls.forPublisher("failover:(tcp://n1:61616,tcp://n2:61616)?randomize=false&priorityBackup=true"));
    }

    @Test
    void aFailoverUrlWithoutOptionsGainsThemAfterAQuestionMark() {
        assertEquals("failover:(tcp://a:1)?" + PUBLISHER_OPTIONS, BrokerUrls.forPublisher("failover:(tcp://a:1)"));
    }

    @Test
    void anOptionAlreadySetIsKept() {
        assertEquals("failover:(tcp://a:1)?timeout=500&startupMaxReconnectAttempts=1&nested.connectionTimeout=3000",
                BrokerUrls.forPublisher("failover:(tcp://a:1)?timeout=500"));
    }

    @Test
    void optionsOfAnInnerBrokerAreNotFailoverOptions() {
        assertEquals("failover:(tcp://a:1?timeout=9)?" + PUBLISHER_OPTIONS,
                BrokerUrls.forPublisher("failover:(tcp://a:1?timeout=9)"));
    }

    @Test
    void aDirectUrlIsUnchanged() {
        assertEquals("tcp://localhost:61616", BrokerUrls.forPublisher("tcp://localhost:61616"));
    }
}
