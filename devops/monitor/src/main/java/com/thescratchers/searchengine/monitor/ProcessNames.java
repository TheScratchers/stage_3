package com.thescratchers.searchengine.monitor;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Display name of a process from its command line, so that the processes of one container can be
 * told apart: the three roles of a worker are each a JVM of the same container.
 *
 * <ul>
 *   <li>{@code java ... -jar /app/search-engine-service.jar} → {@code search} (the role), and likewise
 *       {@code crawler}, {@code indexer}, {@code broker} and {@code monitor};</li>
 *   <li>a script run by a shell, {@code bash /app/worker-entrypoint.sh} → {@code worker-entrypoint.sh};</li>
 *   <li>Nginx, which rewrites its command line as {@code nginx: worker process} → {@code nginx};</li>
 *   <li>anything else → the file name of the program, e.g. {@code consul}, {@code consul-template}.</li>
 * </ul>
 */
final class ProcessNames {

    private static final Map<String, String> JARS = Map.of(
            "crawler-service.jar", "crawler",
            "indexer-service.jar", "indexer",
            "search-engine-service.jar", "search",
            "broker.jar", "broker",
            "node-monitor.jar", "monitor");

    private static final Set<String> SHELLS = Set.of("sh", "bash", "dash", "ash");

    private ProcessNames() {
    }

    /**
     * Name of a process whose {@code /proc/<pid>/cmdline} is {@code cmdline} (arguments separated by
     * NUL); {@code comm} is used when the command line is empty.
     */
    static String of(String cmdline, String comm) {
        List<String> args = List.of(cmdline.split("\0")).stream().filter(a -> !a.isEmpty()).toList();
        if (args.isEmpty()) {
            return comm.isEmpty() ? "unknown" : comm;
        }
        String program = baseName(args.get(0));
        if (program.equals("java")) {
            int jar = args.indexOf("-jar");
            if (jar >= 0 && jar + 1 < args.size()) {
                String file = baseName(args.get(jar + 1));
                return JARS.getOrDefault(file, file.replaceFirst("\\.jar$", ""));
            }
            return "java";
        }
        if (SHELLS.contains(program) && args.size() > 1 && !args.get(1).startsWith("-")) {
            return baseName(args.get(1));
        }
        // A program that rewrites its command line ("nginx: master process ...") keeps its name first.
        int colon = program.indexOf(':');
        return colon > 0 ? program.substring(0, colon) : program;
    }

    private static String baseName(String path) {
        String first = path.strip().split("\\s+")[0];
        return first.substring(first.lastIndexOf('/') + 1);
    }
}
