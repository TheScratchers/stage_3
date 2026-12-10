import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;

/**
 * Requests a gateway URL every few milliseconds and records which search instance answered, to
 * measure how fast the gateway starts and stops routing to an instance (documents/cluster.md,
 * section 6.1; analysed by Propagation.java).
 *
 * <pre>java devops/evidence/RouteProbe.java &lt;name&gt; &lt;url&gt; [run id]</pre>
 * Appends to {@code benchmarks/results/<run id>/route-<name>.csv}: {@code epoch_ms,status,upstream}.
 * {@code upstream} is the {@code X-Upstream-Addr} header: every instance Nginx tried, separated by
 * {@code ;} (the last one answered). The timeout must stay above the gateway's {@code proxy_read_timeout}
 * (10 s): a frozen instance holds a request that long before Nginx tries another one, and a probe
 * that gives up earlier records no upstream for it. Environment: PROBE_INTERVAL_MS (default 50), PROBE_TIMEOUT_MS
 * (default 12000), PROBE_DURATION (seconds, default: until Ctrl+C). Run it from the repository root.
 */
public class RouteProbe {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: java devops/evidence/RouteProbe.java <name> <url> [run id]");
            System.exit(2);
        }
        String name = args[0], url = args[1];
        String run = args.length > 2 ? args[2] : java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString().replace("-", "") + "_chaos";
        if (!name.matches("[A-Za-z0-9_.-]+") || !run.matches("[A-Za-z0-9_.-]+")) {
            System.err.println("The name and the run id may only hold letters, digits, '.', '_' and '-'");
            System.exit(2);
        }
        long interval = Long.parseLong(System.getenv().getOrDefault("PROBE_INTERVAL_MS", "50"));
        long timeout = Long.parseLong(System.getenv().getOrDefault("PROBE_TIMEOUT_MS", "12000"));
        long duration = Long.parseLong(System.getenv().getOrDefault("PROBE_DURATION", "0"));

        Path dir = Path.of("benchmarks", "results", run);
        Files.createDirectories(dir);
        Path csv = dir.resolve("route-" + name + ".csv");
        boolean fresh = !Files.exists(csv);
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeout)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeout)).GET().build();
        System.out.println("Probing " + url + " every " + interval + " ms -> " + csv + " (Ctrl+C to stop)");

        long started = System.currentTimeMillis(), requests = 0, failures = 0;
        try (BufferedWriter out = Files.newBufferedWriter(csv, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            if (fresh) out.write("epoch_ms,status,upstream\n");
            while (duration == 0 || System.currentTimeMillis() - started < duration * 1000) {
                long t0 = System.currentTimeMillis();
                int status = 0;
                String upstream = "";
                try {
                    HttpResponse<Void> r = client.send(request, HttpResponse.BodyHandlers.discarding());
                    status = r.statusCode();
                    upstream = r.headers().firstValue("X-Upstream-Addr").orElse("").replace(", ", ";").replace(" : ", ";");
                } catch (IOException e) {
                    status = 0;
                } catch (InterruptedException e) {
                    break;
                }
                requests++;
                if (status < 200 || status >= 300) failures++;
                out.write(t0 + "," + status + "," + upstream + "\n");
                out.flush();
                long wait = interval - (System.currentTimeMillis() - t0);
                if (wait > 0) Thread.sleep(wait);
            }
        } finally {
            System.out.println("requests=" + requests + " failures=" + failures);
        }
    }
}
