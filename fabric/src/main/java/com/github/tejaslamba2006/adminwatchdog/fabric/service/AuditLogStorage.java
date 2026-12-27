package com.github.tejaslamba2006.adminwatchdog.fabric.service;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * SQLite-backed audit trail plus commands.log. All access goes through a single background thread,
 * since SQLite serializes writes anyway and this avoids "database is locked" errors.
 */
public final class AuditLogStorage {

    private final Path dataDir;
    private final ConfigManager cfg;
    private final Logger log;
    private final Path logFile;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "AdminWatchdog-AuditLog");
        thread.setDaemon(true);
        return thread;
    });
    private Connection connection;

    public AuditLogStorage(Path dataDir, ConfigManager cfg, Logger log) {
        this.dataDir = dataDir;
        this.cfg = cfg;
        this.log = log;
        this.logFile = dataDir.resolve("commands.log");
        executor.execute(this::open);
        executor.scheduleAtFixedRate(this::cleanup, 1, 24, TimeUnit.HOURS);
    }

    /**
     * Once file reaches maxBytes, renames it to file.1, shifting file.1 to file.2 and so on,
     * then deletes the ones numbered above keep. Zero or less means no limit for either.
     */
    static void rotate(Path file, long maxBytes, int keep) throws IOException {
        if (maxBytes <= 0 || !Files.exists(file) || Files.size(file) < maxBytes) {
            return;
        }
        int free = 1;
        while (Files.exists(numbered(file, free))) {
            free++;
        }
        for (int i = free; i > 1; i--) {
            Files.move(numbered(file, i - 1), numbered(file, i));
        }
        Files.move(file, numbered(file, 1));
        if (keep > 0) {
            for (int i = keep + 1; Files.deleteIfExists(numbered(file, i)); i++) {
            }
        }
    }

    private static Path numbered(Path file, int number) {
        return file.resolveSibling(file.getFileName() + "." + number);
    }

    public void writeFileLog(String logEntry) {
        if (!cfg.isFileLoggingEnabled()) {
            return;
        }
        executor.execute(() -> {
            try {
                rotate(logFile, cfg.getMaxLogFileSizeMb() * 1024L * 1024L, cfg.getKeepOldLogs());
            } catch (IOException e) {
                // Keep appending to the full file: a failed rename must not lose the entry.
                if (cfg.isDebugEnabled()) {
                    log.warn("Failed to rotate commands.log", e);
                }
            }
            try {
                Files.createDirectories(dataDir);
                Files.writeString(logFile, logEntry + System.lineSeparator(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                if (cfg.isDebugEnabled()) {
                    log.warn("Failed to write commands.log", e);
                }
            }
        });
    }

    private void open() {
        try {
            Files.createDirectories(dataDir);
            // Loaded explicitly: the driver is jar-in-jar, so ServiceLoader discovery can miss it.
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("adminwatchdog.db"));
            try (var statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS audit_log (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            ts INTEGER NOT NULL,
                            player TEXT,
                            type TEXT NOT NULL,
                            detail TEXT NOT NULL
                        )""");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_audit_log_player ON audit_log(player)");
            }
        } catch (SQLException | IOException | ClassNotFoundException e) {
            log.error("Failed to open audit log database: {}", e.getMessage());
        }
    }

    public void record(String type, String player, String detail) {
        if (!cfg.isDatabaseLoggingEnabled()) {
            return;
        }

        long now = System.currentTimeMillis();
        executor.execute(() -> {
            if (connection == null) {
                return;
            }
            try (PreparedStatement statement = connection
                    .prepareStatement("INSERT INTO audit_log (ts, player, type, detail) VALUES (?, ?, ?, ?)")) {
                statement.setLong(1, now);
                statement.setString(2, player);
                statement.setString(3, type);
                statement.setString(4, detail);
                statement.executeUpdate();
            } catch (SQLException e) {
                if (cfg.isDebugEnabled()) {
                    log.warn("Failed to write audit log entry: {}", e.getMessage());
                }
            }
        });
    }

    public record Entry(long timestamp, String type, String detail) {
    }

    public CompletableFuture<List<Entry>> getRecentEntries(String player, int limit) {
        CompletableFuture<List<Entry>> future = new CompletableFuture<>();
        executor.execute(() -> {
            List<Entry> entries = new ArrayList<>();
            if (connection == null) {
                future.complete(entries);
                return;
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT ts, type, detail FROM audit_log WHERE player = ? COLLATE NOCASE ORDER BY ts DESC LIMIT ?")) {
                statement.setString(1, player);
                statement.setInt(2, limit);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        entries.add(new Entry(rs.getLong("ts"), rs.getString("type"), rs.getString("detail")));
                    }
                }
                future.complete(entries);
            } catch (SQLException e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    private void cleanup() {
        int retentionDays = cfg.getDatabaseRetentionDays();
        if (retentionDays <= 0 || connection == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays);
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM audit_log WHERE ts < ?")) {
            statement.setLong(1, cutoff);
            statement.executeUpdate();
        } catch (SQLException e) {
            if (cfg.isDebugEnabled()) {
                log.warn("Failed to clean up old audit log entries: {}", e.getMessage());
            }
        }
    }

    public void shutdown() {
        // Periodic cleanup is dropped on shutdown(); already queued writes still run.
        executor.execute(() -> {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
            }
        });
        executor.shutdown();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
