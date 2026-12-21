package io.rca;

import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.*;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.net.*;
import java.net.http.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@RestController
@Profile("lab")
@RequestMapping("/api/lab")
class ServiceLab {
    enum Fault { HEALTHY, POOL, PAYMENT, INVENTORY_DOWN, ORDER_DOWN, LOGIN_FAIL, LOGIN_TIMEOUT }
    enum App { LOGIN, ORDER, INVENTORY, PAYMENT }
    record Step(App service, int status, long millis, String detail) {}
    record Result(Fault scenario, UUID trace, List<Step> steps, Investigator.Report analysis,
                  int checkoutStatus, boolean recovered) {}

    private final Investigator investigator;
    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build();
    private final Map<App,HttpServer> servers = new EnumMap<>(App.class);
    private final Map<App,URI> urls = new ConcurrentHashMap<>();
    private final Map<UUID,Run> runs = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final HikariDataSource db;
    private final Semaphore lock = new Semaphore(1);

    ServiceLab(Investigator investigator) throws Exception {
        this.investigator = investigator;
        var config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:orders_" + UUID.randomUUID());
        config.setMaximumPoolSize(2);
        config.setConnectionTimeout(750);
        db = new HikariDataSource(config);
        try {
            for (App app : App.values()) start(app);
        } catch (Exception failure) {
            close();
            throw failure;
        }
    }

    private void start(App app) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(workers);
        String path = "/" + app.name().toLowerCase(Locale.ROOT);
        server.createContext(path, exchange -> {
            try (exchange) {
                Run run;
                try {
                    run = runs.get(UUID.fromString(exchange.getRequestHeaders().getFirst("X-Trace")));
                } catch (RuntimeException invalid) {
                    run = null;
                }
                int status = 404;
                if (run != null && exchange.getRequestMethod().equals("POST")) {
                    try {
                        status = run.handle(app);
                    } catch (Exception error) {
                        status = 500;
                    }
                }
                exchange.sendResponseHeaders(status, -1);
            }
        });
        server.start();
        servers.put(app, server);
        urls.put(app, URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path));
    }

    @PreDestroy
    void close() {
        servers.values().forEach(server -> server.stop(0));
        workers.shutdownNow();
        client.close();
        db.close();
    }

    @GetMapping
    List<App> services() { return List.of(App.values()); }

    @PostMapping(value="/{fault}", consumes="application/json")
    Result execute(@PathVariable Fault fault) throws Exception {
        if (!lock.tryAcquire()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Lab busy");
        try {
            App offline = switch (fault) {
                case INVENTORY_DOWN -> App.INVENTORY;
                case ORDER_DOWN -> App.ORDER;
                default -> null;
            };
            Run run = new Run(fault);
            int status;
            if (offline != null) servers.remove(offline).stop(0);
            try {
                if (fault == Fault.POOL) {
                    try (var first = db.getConnection(); var second = db.getConnection()) {
                        status = run.checkout();
                    }
                } else status = run.checkout();
            } finally {
                if (offline != null) start(offline);
            }
            boolean recovered = new Run(Fault.HEALTHY).checkout() == 200;
            var report = investigator.analyze(List.copyOf(run.events), true, false);
            return new Result(fault, run.trace, List.copyOf(run.steps), report, status, recovered);
        } finally {
            lock.release();
        }
    }

    private class Run {
        final UUID trace = UUID.randomUUID();
        final Fault fault;
        final List<Step> steps = new CopyOnWriteArrayList<>();
        final List<Splunk.Event> events = new CopyOnWriteArrayList<>();

        Run(Fault fault) { this.fault = fault; }

        int checkout() throws Exception {
            runs.put(trace, this);
            try {
                int login = call(App.LOGIN);
                return login == 200 ? call(App.ORDER) : login;
            } finally {
                runs.remove(trace);
            }
        }

        int handle(App app) throws Exception {
            return switch (app) {
                case LOGIN -> {
                    if (fault == Fault.LOGIN_TIMEOUT) Thread.sleep(900);
                    yield fault == Fault.LOGIN_FAIL ? 401 : 200;
                }
                case INVENTORY -> 200;
                case PAYMENT -> fault == Fault.PAYMENT ? 402 : 200;
                case ORDER -> {
                    try (var connection = db.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("SELECT 1");
                    } catch (SQLTransientConnectionException timeout) {
                        events.add(new Splunk.Event(Instant.now().toString(), app.name(), timeout.getMessage()));
                        yield 503;
                    }
                    if (call(App.INVENTORY) != 200) yield 502;
                    yield call(App.PAYMENT) == 200 ? 200 : 502;
                }
            };
        }

        int call(App app) throws Exception {
            long start = System.nanoTime();
            var request = HttpRequest.newBuilder(urls.get(app)).header("X-Trace", trace.toString())
                    .timeout(Duration.ofMillis(app == App.LOGIN ? 400 : app == App.ORDER ? 6000 : 2000))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            int status;
            String detail;
            try {
                status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                detail = switch (status) {
                    case 200 -> "OK";
                    case 401 -> "Invalid credentials";
                    case 402 -> "Payment declined";
                    case 502 -> "Dependency failed";
                    case 503 -> "DB connection pool exhausted";
                    default -> "Unexpected response";
                };
            } catch (ConnectException refused) {
                status = 503;
                detail = "Connection refused";
            } catch (HttpTimeoutException timeout) {
                status = 504;
                detail = "Request timed out";
            }
            steps.add(new Step(app, status, (System.nanoTime() - start) / 1_000_000, detail));
            if (status != 200 && !detail.startsWith("DB "))
                events.add(new Splunk.Event(Instant.now().toString(), app.name(), detail));
            return status;
        }
    }
}
