package io.rca;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class PoolExhaustionTest {
    record Request(long millis, boolean timeout) {}
    record Phase(String name, int active, int waiting, List<Request> requests) {}

    private Request query(HikariDataSource db) throws SQLException {
        long start = System.nanoTime();
        Connection connection;
        try {
            connection = db.getConnection();
        } catch (SQLTransientConnectionException e) {
            assertTrue(e.getMessage().contains("Connection is not available"));
            assertEquals(Investigator.Signal.POOL, Investigator.Signal.detect(e.getMessage()));
            return new Request(elapsed(start), true);
        }
        try (connection; var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT 1")) {
            assertTrue(result.next());
            assertEquals(1, result.getInt(1));
        }
        return new Request(elapsed(start), false);
    }

    private long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private Phase batch(HikariDataSource db, String name, boolean saturated,
                        Connection releaseEarly) throws Exception {
        var pool = db.getHikariPoolMXBean();
        try (var workers = Executors.newFixedThreadPool(6)) {
            List<Future<Request>> tasks = new ArrayList<>();
            for (int i = 0; i < 6; i++) tasks.add(workers.submit(() -> query(db)));
            int waiting = 0;
            int active = 0;
            if (saturated) {
                long start = System.nanoTime();
                while (pool.getThreadsAwaitingConnection() < 6 && elapsed(start) < 1000)
                    Thread.sleep(5);
                waiting = pool.getThreadsAwaitingConnection();
                active = pool.getActiveConnections();
                assertEquals(6, waiting);
                assertEquals(2, active);
                if (releaseEarly != null) {
                    Thread.sleep(500);
                    releaseEarly.close();
                }
            }
            List<Request> results = new ArrayList<>();
            for (var task : tasks) results.add(task.get(5, TimeUnit.SECONDS));
            if (!saturated) {
                // Sample after the healthy batch has completed.
                active = pool.getActiveConnections();
                waiting = pool.getThreadsAwaitingConnection();
            }
            boolean expectedTimeout = saturated && releaseEarly == null;
            for (var result : results) assertEquals(expectedTimeout, result.timeout());
            System.out.println(name + " waiting=" + waiting + " " + results);
            return new Phase(name, active, waiting, results);
        }
    }

    @Test void blockedWorkersAndRecovery() throws Exception {
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:pooltest");
        config.setMaximumPoolSize(2);
        config.setConnectionTimeout(2000);
        List<Phase> phases = new ArrayList<>();
        try (var db = new HikariDataSource(config)) {
            query(db);
            phases.add(batch(db, "Baseline", false, null));
            try (var first = db.getConnection(); var second = db.getConnection()) {
                phases.add(batch(db, "Delayed release", true, second));
            }
            try (var first = db.getConnection(); var second = db.getConnection()) {
                phases.add(batch(db, "Exhausted", true, null));
            }
            phases.add(batch(db, "Recovered", false, null));
            assertEquals(0, db.getHikariPoolMXBean().getThreadsAwaitingConnection());
        }
        var dir = Files.createDirectories(Path.of("target","scenario"));
        new ObjectMapper().writeValue(dir.resolve("pool.json").toFile(),
                Map.of("completed", Instant.now().toString(), "phases", phases));
    }
}
