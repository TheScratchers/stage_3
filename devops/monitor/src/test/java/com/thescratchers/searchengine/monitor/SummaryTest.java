package com.thescratchers.searchengine.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SummaryTest {

    @TempDir
    Path dir;

    private static ResourceRow search(long timeMs, double cpu, double memMb) {
        return new ResourceRow(timeMs, timeMs / 1000.0, 1.0, "n1", "process", "w", "search", 1, cpu, memMb,
                Double.NaN, Double.NaN);
    }

    private static ResourceRow worker(long timeMs, double rxKb, double txKb) {
        return new ResourceRow(timeMs, timeMs / 1000.0, 1.0, "n1", "container", "w", "", 3, 50, 100, rxKb, txKb);
    }

    @Test
    void aggregatesEverySeries() {
        Summary summary = new Summary();
        for (int i = 1; i <= 20; i++) {
            summary.add(search(i * 1000L, i, 100 + i));
        }
        summary.add(search(21_000, Double.NaN, 130));
        summary.add(worker(1000, 1024, 512));
        summary.add(worker(2000, Double.NaN, Double.NaN));
        summary.add(worker(3000, 1024, 1536));

        assertEquals(List.of(
                // 21 samples, CPU of 20 (one unknown): mean 10.5, nearest-rank p95 = 19th of 20, max 20.
                "n1,process,w,search,21,21.0,10.5,19.0,20.0,111.4,130.0,,",
                "n1,container,w,,3,3.0,50.0,50.0,50.0,100.0,100.0,2.0,2.0"), summary.rows());
    }

    @Test
    void ordersByContainerWithItsProcessesFirstAndTheNodeLast() {
        Summary summary = new Summary();
        summary.add(new ResourceRow(1000, 1, 1, "n1", "node", "", "", 0, 100, 2000, 1, 1));
        summary.add(new ResourceRow(1000, 1, 1, "n1", "container", "w", "", 1, 50, 100, 1, 1));
        summary.add(new ResourceRow(1000, 1, 1, "n1", "process", "w", "search", 1, 50, 100, Double.NaN, Double.NaN));
        summary.add(new ResourceRow(1000, 1, 1, "n1", "container", "g", "", 1, 5, 10, 1, 1));
        summary.add(new ResourceRow(2000, 2, 1, "n1", "process", "g", "nginx", 2, 5, 10, Double.NaN, Double.NaN));
        summary.add(new ResourceRow(2000, 2, 1, "n1", "process", "w", "indexer", 1, 1, 100, Double.NaN, Double.NaN));
        assertEquals(List.of("g/nginx", "g/", "w/indexer", "w/search", "w/", "/"),
                summary.rows().stream().map(r -> r.split(",", -1)[2] + "/" + r.split(",", -1)[3]).toList());
    }

    @Test
    void summarizesAWindowOfAResourcesFile() throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(ResourceRow.HEADER);
        for (int i = 1; i <= 10; i++) {
            lines.add(search(i * 1000L, i * 10, 200).csv());
        }
        Path csv = dir.resolve("resources-n1.csv");
        Files.write(csv, lines);

        Summary window = Summary.of(csv, 4000, 6000);
        assertEquals(List.of("n1,process,w,search,3,3.0,50.0,60.0,60.0,200.0,200.0,,"), window.rows());

        Path out = dir.resolve("resources-summary-n1.csv");
        Summary.of(csv, Long.MIN_VALUE, Long.MAX_VALUE).write(out);
        assertEquals(List.of(Summary.HEADER, "n1,process,w,search,10,10.0,55.0,100.0,100.0,200.0,200.0,,"),
                Files.readAllLines(out));
    }

    @Test
    void rowsSurviveTheirCsvForm() {
        ResourceRow row = new ResourceRow(1733750000123L, 12.5, 1.002, "n2", "container", "ts-b-n2-w1-worker-1", "",
                4, 187.3, 1536.4, 12.0, Double.NaN);
        ResourceRow back = ResourceRow.parse(row.csv());
        assertEquals("1733750000123,12.500,1.002,n2,container,ts-b-n2-w1-worker-1,,4,187.3,1536.4,12.0,", row.csv());
        assertEquals(row.csv(), back.csv());
    }

    @Test
    void refusesAFileThatIsNotAResourcesFile() throws IOException {
        Path csv = dir.resolve("summary.csv");
        Files.write(csv, List.of("clients,requests,errors"));
        assertThrows(IOException.class, () -> Summary.of(csv, 0, 1));
    }
}
