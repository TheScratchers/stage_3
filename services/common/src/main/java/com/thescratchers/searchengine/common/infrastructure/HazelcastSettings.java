package com.thescratchers.searchengine.common.infrastructure;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.NetworkConfig;
import com.hazelcast.config.PartitionGroupConfig;

import java.util.Arrays;
import java.util.List;

/**
 * Hazelcast settings of Design B (documents/cluster.md, sections 4 and 9.2): indexers embed a member
 * ({@link #memberConfig}) and search instances connect as clients ({@link #clientConfig}).
 *
 * @param members      {@code HAZELCAST_MEMBERS}: {@code host:port} of every member (TCP-IP join)
 * @param port         {@code HAZELCAST_PORT}: port of the embedded member
 * @param backupCount  {@code HAZELCAST_BACKUP_COUNT}: synchronous backups of every partition
 * @param clusterName  {@code HAZELCAST_CLUSTER_NAME}
 * @param publicHost   {@code ADVERTISE_HOST}, the address other nodes reach the member at, or
 *                     {@code null} to let Hazelcast pick one (tests)
 * @param hostAware    whether a backup must be on another host than its primary; always in the
 *                     cluster, off only for several members on one host in tests
 */
public record HazelcastSettings(List<String> members, int port, int backupCount, String clusterName,
                                String publicHost, boolean hostAware) {

    public HazelcastSettings {
        members = List.copyOf(members);
    }

    /** The settings of the environment, for a member advertised at {@code advertiseHost}. */
    public static HazelcastSettings fromConfig(String advertiseHost) {
        List<String> members = Arrays.stream(Config.get("HAZELCAST_MEMBERS", "").split(","))
                .map(String::trim).filter(m -> !m.isEmpty()).toList();
        return new HazelcastSettings(members, Config.getInt("HAZELCAST_PORT", 5701),
                Config.getInt("HAZELCAST_BACKUP_COUNT", 1), Config.get("HAZELCAST_CLUSTER_NAME", "thescratchers"),
                advertiseHost, true);
    }

    /** Configuration of a member that holds the index maps. */
    public com.hazelcast.config.Config memberConfig() {
        com.hazelcast.config.Config config = new com.hazelcast.config.Config();
        config.setClusterName(clusterName);
        config.setProperty("hazelcast.logging.type", "slf4j");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        NetworkConfig network = config.getNetworkConfig().setPort(port).setPortAutoIncrement(false);
        if (publicHost != null) {
            network.setPublicAddress(publicHost + ":" + port);
        }
        JoinConfig join = network.getJoin();
        join.getMulticastConfig().setEnabled(false);
        join.getAutoDetectionConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true).setMembers(members);
        if (hostAware) {
            config.getPartitionGroupConfig().setEnabled(true)
                    .setGroupType(PartitionGroupConfig.MemberGroupType.HOST_AWARE);
        }
        for (String map : HazelcastIndex.MAPS) {
            config.addMapConfig(new MapConfig(map).setBackupCount(backupCount).setAsyncBackupCount(0));
        }
        return config;
    }

    /** Configuration of a client of the members, which keeps trying to connect while none answers. */
    public ClientConfig clientConfig() {
        ClientConfig config = new ClientConfig();
        config.setClusterName(clusterName);
        config.setProperty("hazelcast.logging.type", "slf4j");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.getNetworkConfig().setAddresses(members);
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(-1);
        return config;
    }

    /**
     * {@link #clientConfig} for a search instance, which must start and answer {@code /health} even
     * while no member is reachable: the client starts without waiting for a connection and connects
     * (and reconnects after losing every member) in the background. Until it is connected, reads
     * fail and the instance reports itself not ready.
     */
    public ClientConfig asyncClientConfig() {
        ClientConfig config = clientConfig();
        config.getConnectionStrategyConfig().setAsyncStart(true)
                .setReconnectMode(ClientConnectionStrategyConfig.ReconnectMode.ASYNC);
        return config;
    }
}
