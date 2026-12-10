package com.thescratchers.searchengine.apitests;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Data integrity of the cluster after a fault (statement section 5.3, documents/cluster.md section 7.2).
 *
 * <p>For every book of the corpus it asks every crawler whether it holds the book
 * ({@code GET /documents/{id}}), compares the SHA-256 of the header and body of each copy with the
 * expected one, and asks the gateway whether search can see it ({@code GET /api/books/{id}}). The
 * expected checksum of a book is, in this order: the one recorded by an earlier check of the same run
 * (the baseline, taken before the fault), the one of the fixed corpus files
 * ({@code samples/books/<id>.header.txt} and {@code .body.txt}) when the books were served from them,
 * or else the one of the first copy found, so that at least the copies must agree. The status of a
 * book is:
 *
 * <ul>
 *   <li>{@code OK}: held by at least {@code DATALAKE_REPLICAS} crawlers, every copy as expected;</li>
 *   <li>{@code CORRUPT}: a copy differs from the expected contents;</li>
 *   <li>{@code UNDER_REPLICATED}: held by fewer crawlers than required, but readable;</li>
 *   <li>{@code INACCESSIBLE}: no crawler that answered holds it, and some crawler did not answer, so
 *       it may still be on a node that is down (temporary inaccessibility);</li>
 *   <li>{@code LOST}: every crawler answered and none holds it (permanent loss).</li>
 * </ul>
 * Whether search sees the book is reported apart ({@code searchable}).
 *
 * <p>It also sends the searches of {@code corpus-search.json} through the gateway. Each response is
 * compared with the one recorded by the baseline check of the run ({@code asBefore}), so a fault
 * that changes what search returns is reported. Without a baseline every search must answer, and
 * the comparison with the expected results of {@code corpus-search.json} ({@code asExpected}) only
 * counts when the books were served from the fixed corpus ({@code expectedDir}): gutenberg.org has
 * edited some books since it was captured, so the metadata of a fresh download may differ.
 */
public final class IntegrityCheck {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** Status of one book, from best to worst. */
    public enum Status { OK, UNDER_REPLICATED, INACCESSIBLE, CORRUPT, LOST }

    /**
     * What was found for one book.
     *
     * @param holders     crawlers ({@code host:port}) that answered that they hold the book
     * @param unreachable crawlers that did not answer
     * @param corrupt     holders whose copy differs from the expected contents
     */
    public record BookReport(int bookId, Status status, List<String> holders, List<String> unreachable,
                             List<String> corrupt, boolean searchable, String sha256) {
    }

    /**
     * What one search returned.
     *
     * @param status     HTTP status, 0 if the request failed
     * @param sha256     checksum of the response body
     * @param asExpected the case of {@code corpus-search.json} passed; {@code failure} says why not
     * @param asBefore   same status and body as in the baseline, or null without a baseline
     */
    public record SearchReport(String name, int status, String sha256, boolean asExpected, String failure,
                               Boolean asBefore) {

        boolean passed(boolean strict) {
            return asBefore != null ? asBefore : status == 200 && (asExpected || !strict);
        }
    }

    /**
     * What was found for the whole corpus.
     *
     * @param strict the searches must match {@code corpus-search.json} (books served from the fixed corpus)
     */
    public record Report(List<BookReport> books, List<SearchReport> searches, boolean strict) {

        public Map<Status, Integer> counts() {
            Map<Status, Integer> counts = new EnumMap<>(Status.class);
            for (Status status : Status.values()) {
                counts.put(status, 0);
            }
            books.forEach(book -> counts.merge(book.status(), 1, Integer::sum));
            return counts;
        }

        public long searchable() {
            return books.stream().filter(BookReport::searchable).count();
        }

        public long searchesPassed() {
            return searches.stream().filter(search -> search.passed(strict)).count();
        }

        public long searchesAsExpected() {
            return searches.stream().filter(SearchReport::asExpected).count();
        }

        /** True when every book is OK and searchable and every search returns what it should. */
        public boolean intact() {
            return counts().get(Status.OK) == books.size() && searchable() == books.size()
                    && searchesPassed() == searches.size();
        }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final List<String> crawlers;
    private final String searchBase;
    private final int replicas;
    private final Path expectedDir;
    private final Map<Integer, String> baseline;
    private final Map<String, String> searchBaseline;

    /**
     * @param crawlers    {@code host:port} of every crawler of the cluster
     * @param searchBase  public API base, e.g. {@code http://n1/api}; null to skip the search checks
     * @param replicas    {@code DATALAKE_REPLICAS}
     * @param expectedDir directory with the expected {@code <id>.header.txt} and {@code <id>.body.txt},
     *                    or null
     * @param baseline    checksum of each book recorded before the fault ({@link #readBaseline}); may be empty
     * @param searchBaseline status and body checksum of each search recorded before the fault
     *                    ({@link #readSearchBaseline}); may be empty
     */
    public IntegrityCheck(List<String> crawlers, String searchBase, int replicas, Path expectedDir,
                          Map<Integer, String> baseline, Map<String, String> searchBaseline) {
        this.crawlers = List.copyOf(new LinkedHashSet<>(crawlers));
        this.searchBase = searchBase == null ? null : searchBase.replaceAll("/+$", "");
        this.replicas = replicas;
        this.expectedDir = expectedDir;
        this.baseline = Map.copyOf(baseline);
        this.searchBaseline = Map.copyOf(searchBaseline);
    }

    /** Checks every book, then the expected search results of {@code searchCases} (if not null). */
    public Report check(List<Integer> bookIds, Path searchCases) throws IOException {
        List<BookReport> books = new ArrayList<>();
        for (int bookId : bookIds) {
            books.add(checkBook(bookId));
        }
        return new Report(books, searchBase == null || searchCases == null ? List.of() : checkSearches(searchCases),
                expectedDir != null);
    }

    private List<SearchReport> checkSearches(Path searchCases) throws IOException {
        List<CaseRunner.Result> expected = new CaseRunner(searchBase).run(searchCases);
        JsonArray cases = JsonParser.parseString(Files.readString(searchCases, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("cases");
        List<SearchReport> searches = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            String path = cases.get(i).getAsJsonObject().get("path").getAsString();
            CaseRunner.Result result = expected.get(i);
            int status = 0;
            String sha = "";
            try {
                HttpResponse<byte[]> response = http.send(request(searchBase + path), HttpResponse.BodyHandlers.ofByteArray());
                status = response.statusCode();
                sha = sha256(response.body(), new byte[0]);
            } catch (IOException e) {
                // status 0: the search did not answer
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String before = searchBaseline.get(result.name());
            searches.add(new SearchReport(result.name(), status, sha, result.passed(), result.failure().orElse(""),
                    searchBaseline.isEmpty() ? null : (status + " " + sha).equals(before)));
        }
        return searches;
    }

    BookReport checkBook(int bookId) throws IOException {
        Optional<String> reference = Optional.ofNullable(baseline.get(bookId)).or(() -> expected(bookId));
        List<String> holders = new ArrayList<>();
        List<String> unreachable = new ArrayList<>();
        List<String> corrupt = new ArrayList<>();
        for (String crawler : crawlers) {
            String base = "http://" + crawler + "/documents/" + bookId;
            Optional<Integer> status = status(base);
            if (status.isEmpty() || (status.get() != 200 && status.get() != 404)) {
                unreachable.add(crawler);
                continue;
            }
            if (status.get() == 404) {
                continue;
            }
            Optional<String> copy = bytes(base + "/header").flatMap(h -> bytes(base + "/body").map(b -> sha256(h, b)));
            if (copy.isEmpty()) {
                // It stopped answering between the requests: out of reach, not a wrong copy.
                unreachable.add(crawler);
                continue;
            }
            holders.add(crawler);
            if (reference.isEmpty()) {
                reference = copy;
            }
            if (!copy.equals(reference)) {
                corrupt.add(crawler);
            }
        }
        Status status;
        if (!corrupt.isEmpty()) {
            status = Status.CORRUPT;
        } else if (holders.size() >= replicas) {
            status = Status.OK;
        } else if (!holders.isEmpty()) {
            status = Status.UNDER_REPLICATED;
        } else {
            status = unreachable.isEmpty() ? Status.LOST : Status.INACCESSIBLE;
        }
        boolean searchable = searchBase != null && status(searchBase + "/books/" + bookId).orElse(0) == 200;
        return new BookReport(bookId, status, holders, unreachable, corrupt, searchable, reference.orElse(""));
    }

    /** Checksum of the fixed corpus files of the book, or empty when there are none. */
    private Optional<String> expected(int bookId) {
        if (expectedDir == null) {
            return Optional.empty();
        }
        try {
            Path header = expectedDir.resolve(bookId + ".header.txt");
            Path body = expectedDir.resolve(bookId + ".body.txt");
            return Files.isRegularFile(header) && Files.isRegularFile(body)
                    ? Optional.of(sha256(Files.readAllBytes(header), Files.readAllBytes(body))) : Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Optional<Integer> status(String url) {
        try {
            return Optional.of(http.send(request(url), HttpResponse.BodyHandlers.discarding()).statusCode());
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private Optional<byte[]> bytes(String url) {
        try {
            HttpResponse<byte[]> response = http.send(request(url), HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() == 200 ? Optional.of(response.body()) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build();
    }

    /** SHA-256 of a document: its header, a zero byte and its body. */
    static String sha256(byte[] header, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(header);
            digest.update((byte) 0);
            digest.update(body);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * One line per book: {@code book_id,status,holders,unreachable,corrupt,searchable,sha256} (lists
     * joined by ';'). {@code sha256} is the expected checksum, so the file is the baseline of later checks.
     */
    public static void writeCsv(Report report, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("book_id,status,holders,unreachable,corrupt,searchable,sha256");
        for (BookReport book : report.books()) {
            lines.add(book.bookId() + "," + book.status() + "," + String.join(";", book.holders()) + ","
                    + String.join(";", book.unreachable()) + "," + String.join(";", book.corrupt()) + ","
                    + book.searchable() + "," + book.sha256());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** The checksums of an earlier {@link #writeCsv} file, by book id (books without one are left out). */
    public static Map<Integer, String> readBaseline(Path file) throws IOException {
        Map<Integer, String> checksums = new HashMap<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (String line : lines.subList(1, lines.size())) {
            String[] columns = line.split(",", -1);
            if (columns.length >= 7 && !columns[6].isEmpty()) {
                checksums.put(Integer.parseInt(columns[0]), columns[6]);
            }
        }
        return checksums;
    }

    /** One line per search: {@code status,sha256,as_expected,name}; the baseline of the searches of later checks. */
    public static void writeSearches(Report report, Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("status,sha256,as_expected,name");
        for (SearchReport search : report.searches()) {
            lines.add(search.status() + "," + search.sha256() + "," + search.asExpected() + "," + search.name());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** The searches of an earlier {@link #writeSearches} file: name to {@code "status sha256"}. */
    public static Map<String, String> readSearchBaseline(Path file) throws IOException {
        Map<String, String> searches = new HashMap<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (String line : lines.subList(1, lines.size())) {
            String[] columns = line.split(",", 4);
            searches.put(columns[3], columns[0] + " " + columns[1]);
        }
        return searches;
    }

    /** Totals of the report, one per line, followed by the failed search cases. */
    public static String summary(Report report) {
        StringBuilder text = new StringBuilder();
        text.append("books ").append(report.books().size()).append('\n');
        report.counts().forEach((status, count) -> text.append(status.name().toLowerCase()).append(' ')
                .append(count).append('\n'));
        text.append("searchable ").append(report.searchable()).append('\n');
        int total = report.searches().size();
        text.append("searches_ok ").append(report.searchesPassed()).append('/').append(total).append(
                report.searches().stream().anyMatch(search -> search.asBefore() != null) ? " (same answer as the baseline)"
                        : report.strict() ? " (as in corpus-search.json)" : " (answered)").append('\n');
        text.append("searches_as_corpus ").append(report.searchesAsExpected()).append('/').append(total).append('\n');
        Set<String> unreachable = new LinkedHashSet<>();
        report.books().forEach(book -> unreachable.addAll(book.unreachable()));
        text.append("unreachable_crawlers ").append(unreachable.isEmpty() ? "-" : String.join(";", unreachable))
                .append('\n');
        for (SearchReport search : report.searches()) {
            if (!search.passed(report.strict())) {
                text.append("FAIL ").append(search.name()).append(": ").append(search.asBefore() != null
                        ? "status " + search.status() + ", answer differs from the baseline"
                        : search.status() != 200 ? "status " + search.status() : search.failure()).append('\n');
            } else if (!search.asExpected()) {
                text.append("DIFFERS FROM CORPUS ").append(search.name()).append(": ").append(search.failure())
                        .append('\n');
            }
        }
        text.append(report.intact() ? "INTACT" : "NOT INTACT").append('\n');
        return text.toString();
    }
}
