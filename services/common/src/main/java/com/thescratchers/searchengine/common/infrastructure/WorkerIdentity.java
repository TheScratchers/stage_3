package com.thescratchers.searchengine.common.infrastructure;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.Objects;

/**
 * Identity of the worker a service runs in (documents/cluster.md, sections 3 and 4).
 *
 * @param nodeName      physical node ({@code NODE_NAME}, default the host name)
 * @param workerId      worker, unique in the cluster ({@code WORKER_ID}, default {@code <node>-w1})
 * @param advertiseHost address other nodes use to reach this worker ({@code ADVERTISE_HOST},
 *                      default the first non-loopback IPv4 address)
 */
public record WorkerIdentity(String nodeName, String workerId, String advertiseHost) {

    public WorkerIdentity {
        Objects.requireNonNull(nodeName, "nodeName");
        Objects.requireNonNull(workerId, "workerId");
        Objects.requireNonNull(advertiseHost, "advertiseHost");
    }

    /** Reads the identity from {@link Config}, applying the defaults of the contract. */
    public static WorkerIdentity fromConfig() {
        String node = Config.get("NODE_NAME", hostName());
        String worker = Config.get("WORKER_ID", node + "-w1");
        String advertise = Config.get("ADVERTISE_HOST", firstNonLoopbackIpv4());
        return new WorkerIdentity(node, worker, advertise);
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "localhost";
        }
    }

    static String firstNonLoopbackIpv4() {
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (SocketException e) {
            // fall through to the loopback address
        }
        return "127.0.0.1";
    }
}
