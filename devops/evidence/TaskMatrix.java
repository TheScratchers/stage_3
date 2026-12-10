import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Builds the node-by-task matrix of documents/cluster.md (section 10) from the task log lines:
 *
 * <pre>task=&lt;ingest|index|search&gt; task_id=&lt;id&gt; book_id=&lt;id or -&gt; worker=&lt;id&gt; node=&lt;name&gt; outcome=&lt;ok|failed|duplicate&gt; ms=&lt;n&gt;</pre>
 *
 * Usage (JDK 21, from the repository root):
 * <pre>java devops/evidence/TaskMatrix.java benchmarks/results/&lt;run id&gt;</pre>
 * It reads every {@code logs-*.log} of the run directory (see collect-logs), or the files given
 * after the first argument, and writes {@code task-matrix.csv} (task, node, worker, outcome, count)
 * and {@code book-trail.csv} (one row per book and task_id: the worker that ingested it and the one
 * that indexed it) next to them. The tables are also printed.
 */
public class TaskMatrix {
    private static final Pattern LINE = Pattern.compile(
            "task=(ingest|index|search) task_id=(\\S+) book_id=(\\S+) worker=(\\S+) node=(\\S+) outcome=(\\S+) ms=(\\d+)");

    record Task(String task, String taskId, String bookId, String worker, String node, String outcome) {}

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("Usage: java devops/evidence/TaskMatrix.java <run dir> [log file...]");
            System.exit(2);
        }
        Path dir = Path.of(args[0]);
        List<Path> logs = new ArrayList<>();
        if (args.length > 1) {
            for (int i = 1; i < args.length; i++) logs.add(Path.of(args[i]));
        } else {
            try (Stream<Path> s = Files.list(dir)) {
                s.filter(p -> p.getFileName().toString().matches("logs-.*\\.log")).sorted().forEach(logs::add);
            }
        }
        if (logs.isEmpty()) {
            System.err.println("No logs-*.log in " + dir + ": run collect-logs on every node first.");
            System.exit(1);
        }

        List<Task> tasks = new ArrayList<>();
        for (Path log : logs) {
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                Matcher m = LINE.matcher(line);
                if (m.find()) tasks.add(new Task(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), m.group(6)));
            }
        }
        if (tasks.isEmpty()) {
            System.err.println("No task= lines in " + logs.size() + " log file(s).");
            System.exit(1);
        }

        // Matrix: (task, node, worker, outcome) -> count.
        Map<String, Integer> counts = new TreeMap<>();
        for (Task t : tasks) counts.merge(String.join(",", t.task(), t.node(), t.worker(), t.outcome()), 1, Integer::sum);
        StringBuilder csv = new StringBuilder("task,node,worker,outcome,count\n");
        counts.forEach((k, v) -> csv.append(k).append(',').append(v).append('\n'));
        Files.writeString(dir.resolve("task-matrix.csv"), csv.toString());

        // Readable table: one row per node and worker, one column per task (ok/failed/duplicate).
        Map<String, Map<String, int[]>> table = new TreeMap<>();
        TreeSet<String> kinds = new TreeSet<>();
        for (Task t : tasks) {
            kinds.add(t.task());
            int[] c = table.computeIfAbsent(t.node() + " " + t.worker(), k -> new TreeMap<>()).computeIfAbsent(t.task(), k -> new int[3]);
            c[switch (t.outcome()) { case "ok" -> 0; case "failed" -> 1; default -> 2; }]++;
        }
        System.out.println("Tasks read: " + tasks.size() + " from " + logs.size() + " log file(s)");
        System.out.printf("%-16s", "node worker");
        for (String k : kinds) System.out.printf("%-22s", k + " ok/fail/dup");
        System.out.println();
        table.forEach((who, row) -> {
            System.out.printf("%-16s", who);
            for (String k : kinds) {
                int[] c = row.getOrDefault(k, new int[3]);
                System.out.printf("%-22s", c[0] + "/" + c[1] + "/" + c[2]);
            }
            System.out.println();
        });

        // Book trail: who ingested and who indexed each book, joined by task_id (queue tasks only).
        Map<String, String[]> trail = new LinkedHashMap<>();
        for (Task t : tasks) {
            if (t.taskId().equals("-") || t.bookId().equals("-") || t.task().equals("search")) continue;
            String[] row = trail.computeIfAbsent(t.bookId() + "," + t.taskId(), k -> new String[] {"", ""});
            String who = t.node() + "/" + t.worker() + ":" + t.outcome();
            int i = t.task().equals("ingest") ? 0 : 1;
            row[i] = row[i].isEmpty() ? who : row[i] + " " + who;
        }
        StringBuilder tc = new StringBuilder("book_id,task_id,ingested_by,indexed_by\n");
        int crossNode = 0, complete = 0;
        for (Map.Entry<String, String[]> e : trail.entrySet()) {
            String[] r = e.getValue();
            tc.append(e.getKey()).append(',').append(r[0]).append(',').append(r[1]).append('\n');
            if (!r[0].isEmpty() && !r[1].isEmpty()) {
                complete++;
                if (!r[0].split("/")[0].equals(r[1].split("/")[0])) crossNode++;
            }
        }
        Files.writeString(dir.resolve("book-trail.csv"), tc.toString());
        System.out.println("Books followed from ingest to index: " + complete + " (" + crossNode + " crossed to another node)");
        System.out.println("Written: " + dir.resolve("task-matrix.csv") + ", " + dir.resolve("book-trail.csv"));
    }
}
