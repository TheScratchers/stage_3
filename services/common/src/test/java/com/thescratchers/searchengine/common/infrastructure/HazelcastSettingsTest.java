package com.thescratchers.searchengine.common.infrastructure;

import com.hazelcast.config.NetworkConfig;
import com.hazelcast.config.PartitionGroupConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HazelcastSettingsTest {

    @AfterEach
    void clearProperties() {
        List.of("HAZELCAST_MEMBERS", "HAZELCAST_PORT", "HAZELCAST_BACKUP_COUNT").forEach(System::clearProperty);
    }

    @Test
    void readsTheSettingsOfSection4() {
        System.setProperty("HAZELCAST_MEMBERS", " n1:5701, n2:5701 ,,n2:5702");
        System.setProperty("HAZELCAST_PORT", "5702");

        HazelcastSettings settings = HazelcastSettings.fromConfig("10.0.0.2");

        assertEquals(new HazelcastSettings(List.of("n1:5701", "n2:5701", "n2:5702"), 5702, 1, "thescratchers",
                "10.0.0.2", true), settings);
    }

    @Test
    void aMemberJoinsByTcpIpOnItsPortWithHostAwareBackups() {
        com.hazelcast.config.Config config = new HazelcastSettings(List.of("n1:5701", "n2:5701"), 5701, 2,
                "lab", "10.0.0.1", true).memberConfig();

        NetworkConfig network = config.getNetworkConfig();
        assertEquals("lab", config.getClusterName());
        assertEquals(5701, network.getPort());
        assertFalse(network.isPortAutoIncrement());
        assertEquals("10.0.0.1:5701", network.getPublicAddress());
        assertFalse(network.getJoin().getMulticastConfig().isEnabled());
        assertEquals(List.of("n1:5701", "n2:5701"), network.getJoin().getTcpIpConfig().getMembers());
        assertTrue(config.getPartitionGroupConfig().isEnabled());
        assertEquals(PartitionGroupConfig.MemberGroupType.HOST_AWARE, config.getPartitionGroupConfig().getGroupType());
        HazelcastIndex.MAPS.forEach(map -> assertEquals(2, config.getMapConfig(map).getBackupCount()));
    }

    @Test
    void aSearchInstanceStartsItsClientWithoutWaitingForTheMembers() {
        HazelcastSettings settings = new HazelcastSettings(List.of("n1:5701"), 5701, 1, "lab", "10.0.0.1", true);

        assertEquals(false, settings.clientConfig().getConnectionStrategyConfig().isAsyncStart());
        var async = settings.asyncClientConfig().getConnectionStrategyConfig();
        assertEquals(true, async.isAsyncStart());
        assertEquals(com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode.ASYNC, async.getReconnectMode());
        assertEquals(-1, async.getConnectionRetryConfig().getClusterConnectTimeoutMillis());
        assertEquals(List.of("n1:5701"), settings.asyncClientConfig().getNetworkConfig().getAddresses());
    }
}
