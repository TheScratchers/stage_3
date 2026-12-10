package com.thescratchers.searchengine.search.infrastructure.adapters.peers;

import com.thescratchers.searchengine.common.infrastructure.IndexSyncRoutes;
import com.thescratchers.searchengine.common.model.BookRecord;
import com.thescratchers.searchengine.common.model.ChangePage;
import com.thescratchers.searchengine.common.model.ChangeType;
import com.thescratchers.searchengine.common.model.IndexChange;
import com.thescratchers.searchengine.search.infrastructure.adapters.datamart.SqliteIndexCopy;
import io.javalin.Javalin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Calls the real {@link IndexSyncRoutes}, served over the feed of an index copy. */
class HttpPeerFeedsTest {

    private static final String ORIGIN = "n1-w1:3f2a";

    @TempDir
    Path dir;

    private final HttpPeerFeeds feeds = new HttpPeerFeeds();
    private Javalin app;

    @AfterEach
    void tearDown() {
        if (app != null) {
            app.stop();
        }
    }

    @Test
    void readsTheVersionsAndPagesThePeerServes() throws Exception {
        IndexChange pride = new IndexChange(1, ChangeType.UPSERT, "2026-12-15T17:30:00Z",
                new BookRecord(1342, "Pride and Prejudice", "Jane Austen", "en", 1998),
                Map.of("pride", 50, "prejudice", 8));
        IndexChange removed = IndexChange.delete(2, "2026-12-15T17:31:00.5Z", 11);
        String peer = serve(new ChangePage(ORIGIN, 3, List.of(pride, removed)));

        assertEquals(Map.of(ORIGIN, 3L), feeds.versions(peer));
        assertEquals(Optional.of(new ChangePage(ORIGIN, 1, List.of(pride))), feeds.changes(peer, ORIGIN, 0, 1));
        assertEquals(Optional.of(new ChangePage(ORIGIN, 3, List.of(removed))), feeds.changes(peer, ORIGIN, 1, 10));
    }

    @Test
    void anOriginThePeerDoesNotHoldIsEmpty() throws Exception {
        String peer = serve(new ChangePage(ORIGIN, 1, List.of()));

        assertEquals(Optional.empty(), feeds.changes(peer, "n9-w1:unknown", 0, 10));
    }

    @Test
    void anErrorAnswerIsAnIOException() throws Exception {
        String peer = serve(new ChangePage(ORIGIN, 1, List.of()));

        assertThrows(IOException.class, () -> feeds.changes(peer, ORIGIN, 0, 0));
    }

    @Test
    void anUnreadableBodyIsAnIOException() {
        app = Javalin.create().get("/index/versions", ctx -> ctx.result("not json")).start(0);

        assertThrows(IOException.class, () -> feeds.versions("localhost:" + app.port()));
    }

    @Test
    void aPeerThatIsDownIsAnIOException() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertThrows(IOException.class, () -> feeds.versions("localhost:" + closedPort));
        assertThrows(IOException.class, () -> feeds.versions("not a host"));
    }

    private String serve(ChangePage page) throws Exception {
        SqliteIndexCopy copy = new SqliteIndexCopy(dir.resolve("peer.db"));
        copy.apply(page);
        app = Javalin.create();
        new IndexSyncRoutes(copy.feed()).register(app);
        app.start(0);
        return "localhost:" + app.port();
    }
}
