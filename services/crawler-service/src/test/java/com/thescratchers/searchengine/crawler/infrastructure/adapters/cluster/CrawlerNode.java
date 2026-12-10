package com.thescratchers.searchengine.crawler.infrastructure.adapters.cluster;

import com.thescratchers.searchengine.common.infrastructure.ConsulCatalog;
import com.thescratchers.searchengine.common.infrastructure.Readiness;
import com.thescratchers.searchengine.common.infrastructure.WorkerIdentity;
import com.thescratchers.searchengine.crawler.CrawlerApp;
import com.thescratchers.searchengine.crawler.architecture.domain.DownloadException;
import com.thescratchers.searchengine.crawler.architecture.operations.BookDownloader;
import com.thescratchers.searchengine.crawler.architecture.operations.DocumentService;
import com.thescratchers.searchengine.crawler.architecture.operations.IngestionService;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.DatalakeLayout;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.FileSystemDatalake;
import com.thescratchers.searchengine.crawler.infrastructure.adapters.datalake.SqliteIngestionLog;
import io.javalin.Javalin;

import java.nio.file.Path;
import java.time.Clock;

/** A crawler serving the {@code /documents} routes over its own datalake in {@code dir}. */
final class CrawlerNode implements AutoCloseable {

    final String node;
    final String workerId;
    final SqliteIngestionLog log;
    final FileSystemDatalake datalake;
    final Javalin app;

    CrawlerNode(Path dir, String node, String workerId) throws Exception {
        this.node = node;
        this.workerId = workerId;
        this.datalake = new FileSystemDatalake(dir.resolve("datalake"), DatalakeLayout.BOOK_BASED);
        this.log = new SqliteIngestionLog(dir.resolve("datalake/ingestion.db"));
        IngestionService ingestion = new IngestionService(new BookDownloader(id -> {
            throw new DownloadException(id, DownloadException.Reason.NOT_FOUND, "no Gutenberg here");
        }, datalake, Clock.systemUTC()), log, event -> { });
        WorkerIdentity identity = new WorkerIdentity(node, workerId, "127.0.0.1");
        this.app = CrawlerApp.start(0, ingestion, identity, Readiness.Check.alwaysReady(), null,
                new DocumentService(log, datalake));
    }

    String location() {
        return "127.0.0.1:" + app.port();
    }

    ConsulCatalog.Instance instance() {
        return new ConsulCatalog.Instance(workerId, node, "127.0.0.1", app.port());
    }

    @Override
    public void close() {
        app.stop();
    }
}
