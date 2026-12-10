import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes how long the gateway took to stop routing to an instance that left, and to start routing
 * to one that joined or came back (documents/cluster.md, section 6.1: target under 5 s).
 *
 * <pre>java devops/evidence/Propagation.java &lt;run dir&gt; &lt;probe name&gt; [n1=&lt;ip&gt; ...]</pre>
 * Inputs in the run directory: every {@code chaos-events*.csv} (written by devops/chaos/chaos.sh, on the
 * computer that injects each crash, stop, freeze and recover of a worker; name the copy of each node
 * {@code chaos-events-<node>.csv}, they are merged and ordered by time) and {@code route-<name>.csv} (RouteProbe). The
 * address of each node is taken from the arguments, else from {@code N<k>_HOST} in
 * devops/deployment/cluster.env; with {@code host-gateway} (one computer) give it explicitly.
 *
 * <ul>
 *   <li>crash, stop, freeze: <b>leave</b> = time from the fault to the last request in which Nginx
 *       still tried that instance (including attempts that failed and were retried elsewhere);</li>
 *   <li>recover: <b>join</b> = time from the start to the first request answered by that instance.</li>
 * </ul>
 * It also counts the requests that did not answer 2xx between the event and the next event of the
 * same node. The times compare the clock of the node that injected the fault with the one of the
 * computer running the probe, so the clocks must be synchronised (NTP) before the run. Writes
 * {@code propagation.csv} next to the inputs and prints it.
 */
public class Propagation {
    record Event(long ms, String action, String node) {}
    record Sample(long ms, int status, List<String> upstream) {}

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("Usage: java devops/evidence/Propagation.java <run dir> <probe name> [n1=<ip> ...]");
            System.exit(2);
        }
        Path dir = Path.of(args[0]);
        Map<String, String> hosts = new HashMap<>();
        Path env = Path.of("devops", "deployment", "cluster.env");
        if (Files.exists(env)) {
            for (String l : Files.readAllLines(env)) {
                if (l.matches("N\\d+_HOST=.*")) hosts.put(l.substring(0, l.indexOf('_')).toLowerCase(), l.substring(l.indexOf('=') + 1).trim());
            }
        }
        for (int i = 2; i < args.length; i++) {
            String[] kv = args[i].split("=", 2);
            if (kv.length == 2) hosts.put(kv[0], kv[1]);
        }

        // chaos.sh writes chaos-events.csv on the computer that injects the fault: the copies of the
        // nodes are read together (chaos-events*.csv), merged and ordered by time.
        List<Event> events = new ArrayList<>();
        List<Path> eventFiles;
        try (var files = Files.list(dir)) {
            eventFiles = files.filter(f -> f.getFileName().toString().matches("chaos-events.*\\.csv")).sorted().toList();
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Path file : eventFiles) {
            for (String l : Files.readAllLines(file).stream().skip(1).toList()) {
                String[] c = l.split(",");
                // time_utc,epoch_ms,action,design,node,worker,component,container
                if (c.length >= 8 && c[6].equals("worker") && seen.add(l)) events.add(new Event(Long.parseLong(c[1]), c[2], c[4]));
            }
        }
        events.sort(java.util.Comparator.comparingLong(Event::ms));
        List<Sample> samples = new ArrayList<>();
        for (String l : Files.readAllLines(dir.resolve("route-" + args[1] + ".csv")).stream().skip(1).toList()) {
            String[] c = l.split(",", 3);
            if (c.length < 3) continue;
            List<String> up = new ArrayList<>();
            for (String a : c[2].split(";")) if (!a.isBlank()) up.add(a.trim());
            samples.add(new Sample(Long.parseLong(c[0]), Integer.parseInt(c[1]), up));
        }
        if (events.isEmpty() || samples.isEmpty()) {
            System.err.println("Nothing to analyse: " + events.size() + " worker event(s), " + samples.size() + " probe sample(s).");
            System.exit(1);
        }

        StringBuilder csv = new StringBuilder("event_epoch_ms,action,node,host,kind,propagation_ms,non_2xx_requests\n");
        System.out.printf("%-14s %-8s %-5s %-16s %-6s %-16s %s%n", "event_epoch_ms", "action", "node", "host", "kind", "propagation_ms", "non_2xx");
        for (int i = 0; i < events.size(); i++) {
            Event e = events.get(i);
            String host = hosts.get(e.node());
            if (host == null || host.equals("host-gateway")) {
                System.err.println("No address for " + e.node() + ": pass " + e.node() + "=<ip> (cluster.env has host-gateway).");
                System.exit(1);
            }
            long until = Long.MAX_VALUE;
            for (int j = i + 1; j < events.size(); j++) if (events.get(j).node().equals(e.node())) { until = events.get(j).ms(); break; }
            boolean leaves = !e.action().equals("recover");
            long found = -1;
            int bad = 0;
            for (Sample s : samples) {
                if (s.ms() < e.ms() || s.ms() >= until) continue;
                if (s.status() < 200 || s.status() >= 300) bad++;
                if (leaves) {
                    if (s.upstream().stream().anyMatch(a -> hostOf(a).equals(host))) found = s.ms();
                } else if (found < 0 && !s.upstream().isEmpty() && hostOf(s.upstream().get(s.upstream().size() - 1)).equals(host)) {
                    found = s.ms();
                }
            }
            String kind = leaves ? "leave" : "join";
            // leave: last attempt on the instance (0 if the gateway never tried it again); join: -1 if it never answered.
            long ms = leaves ? (found < 0 ? 0 : found - e.ms()) : (found < 0 ? -1 : found - e.ms());
            csv.append(e.ms()).append(',').append(e.action()).append(',').append(e.node()).append(',').append(host).append(',')
                    .append(kind).append(',').append(ms).append(',').append(bad).append('\n');
            System.out.printf("%-14d %-8s %-5s %-16s %-6s %-16d %d%n", e.ms(), e.action(), e.node(), host, kind, ms, bad);
        }
        Files.writeString(dir.resolve("propagation.csv"), csv.toString());
        System.out.println("Written: " + dir.resolve("propagation.csv") + "   (join -1 = it never answered)");
    }

    private static String hostOf(String addr) {
        int i = addr.lastIndexOf(':');
        return i < 0 ? addr : addr.substring(0, i);
    }
}
