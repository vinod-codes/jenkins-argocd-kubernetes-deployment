package com.vinodg.registerapp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Register App — a tiny user-registration web app served by the JDK's built-in
 * HTTP server (no framework, no runtime dependencies).
 *
 * <ul>
 *   <li>GET  /          — registration form</li>
 *   <li>GET  /health    — {"status":"ok","service":"register-app"}</li>
 *   <li>POST /register  — form fields name, email, password</li>
 *   <li>GET  /users     — registered users, paged with ?limit=&amp;offset=
 *       (no passwords, ever; total in the X-Total-Count header)</li>
 *   <li>GET  /users/{id} — one registered user</li>
 * </ul>
 */
public final class RegisterApp {

    static final int DEFAULT_PORT = 8080;

    /**
     * Largest registration body accepted. A real form post is a few
     * hundred bytes; anything bigger is rejected with 413 instead of
     * being read into memory without limit.
     */
    static final int MAX_BODY_BYTES = 16 * 1024;

    /** Default /users page size and the largest page a caller may ask for. */
    static final int DEFAULT_PAGE_LIMIT = 100;
    static final int MAX_PAGE_LIMIT = 500;

    private final UserStore store = new UserStore();
    private final RegistrationRateLimiter rateLimiter =
            new RegistrationRateLimiter(10, 60_000);

    /**
     * Fixed-window per-address limiter for POST /register. Each
     * registration costs a 210k-iteration PBKDF2 hash by design, so
     * an unlimited endpoint is a CPU-amplification button for anyone
     * who can reach it. Ten registrations a minute per address is
     * far above human use. Windows are pruned opportunistically so
     * the map cannot grow without bound.
     */
    static final class RegistrationRateLimiter {
        private final int maxPerWindow;
        private final long windowMillis;
        private final java.util.concurrent.ConcurrentHashMap<String, long[]> windows =
                new java.util.concurrent.ConcurrentHashMap<>();

        RegistrationRateLimiter(int maxPerWindow, long windowMillis) {
            this.maxPerWindow = maxPerWindow;
            this.windowMillis = windowMillis;
        }

        /** Returns seconds to wait when limited, or 0 when allowed. */
        long tryAcquire(String key, long nowMillis) {
            long[] window = windows.compute(key, (k, existing) -> {
                if (existing == null || nowMillis - existing[0] >= windowMillis) {
                    return new long[] {nowMillis, 1};
                }
                existing[1]++;
                return existing;
            });
            if (windows.size() > 1000) {
                windows.entrySet().removeIf(
                        e -> nowMillis - e.getValue()[0] >= windowMillis);
            }
            if (window[1] > maxPerWindow) {
                long remaining = window[0] + windowMillis - nowMillis;
                return Math.max(1, (remaining + 999) / 1000);
            }
            return 0;
        }
    }

    public static void main(String[] args) throws IOException {
        RegisterApp app = new RegisterApp();
        int port = parsePort(System.getenv("PORT"));
        HttpServer server = app.createServer(port);
        // Stop accepting requests and drain briefly on SIGTERM (the
        // signal Kubernetes sends) instead of dying mid-request.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(2)));
        server.start();
        System.out.println("Register App listening on port " + port);
    }

    /**
     * Parses the PORT environment variable. A missing, blank, non-numeric or
     * out-of-range value falls back to the default port with a warning on
     * stderr, instead of crashing startup with NumberFormatException — the
     * deployment manifest sets PORT, so a typo there must not kill the pod.
     */
    static int parsePort(String portEnv) {
        if (portEnv == null || portEnv.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            int port = Integer.parseInt(portEnv.trim());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException("port out of range: " + portEnv);
            }
            return port;
        } catch (NumberFormatException e) {
            System.err.println("Warning: invalid PORT '" + portEnv
                    + "', using default port " + DEFAULT_PORT);
            return DEFAULT_PORT;
        }
    }

    HttpServer createServer(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", this::handleHome);
        server.createContext("/health", this::handleHealth);
        server.createContext("/register", this::handleRegister);
        server.createContext("/users", this::handleUsers);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        return server;
    }

    UserStore getStore() {
        return store;
    }

    private void handleHome(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, "GET");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if (!"/".equals(path)) {
            send(exchange, 404, "text/plain", "Not found");
            return;
        }
        try (InputStream in = getClass().getResourceAsStream("/static/index.html")) {
            if (in == null) {
                send(exchange, 500, "text/plain", "Registration page is missing");
                return;
            }
            byte[] page = in.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            // The page carries one inline <style> and one inline
            // <script> (the fetch-based form submit), so style/script
            // need 'unsafe-inline' and the fetch needs connect-src
            // 'self'. Everything else stays denied: no framing, no
            // outside resources, no form posts anywhere but here.
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'none'; style-src 'unsafe-inline'; "
                            + "script-src 'unsafe-inline'; connect-src 'self'; "
                            + "form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
            exchange.sendResponseHeaders(200, page.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(page);
            }
        }
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, "GET");
            return;
        }
        // HttpServer contexts match by prefix, so /healthcheck would
        // land here too; only the exact path is the health endpoint.
        if (!"/health".equals(exchange.getRequestURI().getPath())) {
            send(exchange, 404, "text/plain", "Not found");
            return;
        }
        send(exchange, 200, "application/json",
                "{\"status\":\"ok\",\"service\":\"register-app\"}");
    }

    private void handleRegister(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, "POST");
            return;
        }
        if (!"/register".equals(exchange.getRequestURI().getPath())) {
            send(exchange, 404, "text/plain", "Not found");
            return;
        }
        // Rate-limit before reading the body or hashing anything:
        // the cheapest possible rejection for an abusive caller.
        String clientAddress = exchange.getRemoteAddress() == null
                ? "unknown"
                : exchange.getRemoteAddress().getAddress().getHostAddress();
        long retryAfter = rateLimiter.tryAcquire(clientAddress, System.currentTimeMillis());
        if (retryAfter > 0) {
            exchange.getResponseHeaders().set("Retry-After", String.valueOf(retryAfter));
            send(exchange, 429, "application/json",
                    "{\"error\":\"Too many registrations from this address, please retry later.\"}");
            return;
        }
        byte[] bodyBytes = readBody(exchange.getRequestBody());
        if (bodyBytes == null) {
            send(exchange, 413, "application/json",
                    "{\"error\":\"Request body too large.\"}");
            return;
        }
        try {
            Map<String, String> form = parseForm(new String(bodyBytes, StandardCharsets.UTF_8));
            User user = store.register(
                    form.get("name"), form.get("email"), form.get("password"));
            send(exchange, 201, "application/json", user.toJson());
        } catch (IllegalArgumentException e) {
            send(exchange, 400, "application/json",
                    "{\"error\":\"" + User.escape(e.getMessage()) + "\"}");
        } catch (IllegalStateException e) {
            // The in-memory store is at its cap: a server-side limit,
            // not a bad request, so 503 rather than 400.
            send(exchange, 503, "application/json",
                    "{\"error\":\"" + User.escape(e.getMessage()) + "\"}");
        }
    }

    /**
     * Reads at most {@link #MAX_BODY_BYTES} bytes. Returns null when the
     * body is larger, so the caller can answer 413 without ever holding
     * an unbounded body in memory.
     */
    static byte[] readBody(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        return bytes.length > MAX_BODY_BYTES ? null : bytes;
    }

    private void handleUsers(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            methodNotAllowed(exchange, "GET");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if ("/users".equals(path) || "/users/".equals(path)) {
            int[] page;
            try {
                page = parsePagination(exchange.getRequestURI().getRawQuery());
            } catch (IllegalArgumentException e) {
                send(exchange, 400, "application/json",
                        "{\"error\":\"" + User.escape(e.getMessage()) + "\"}");
                return;
            }
            exchange.getResponseHeaders().set("X-Total-Count", String.valueOf(store.count()));
            StringBuilder json = new StringBuilder("[");
            boolean first = true;
            for (User user : store.list(page[0], page[1])) {
                if (!first) {
                    json.append(",");
                }
                json.append(user.toJson());
                first = false;
            }
            json.append("]");
            send(exchange, 200, "application/json", json.toString());
            return;
        }
        if (!path.startsWith("/users/")) {
            send(exchange, 404, "application/json", "{\"error\":\"Not found.\"}");
            return;
        }
        String idPart = path.substring("/users/".length());
        try {
            long id = Long.parseLong(idPart);
            User user = store.findById(id);
            if (user == null) {
                send(exchange, 404, "application/json", "{\"error\":\"User not found.\"}");
            } else {
                send(exchange, 200, "application/json", user.toJson());
            }
        } catch (NumberFormatException e) {
            send(exchange, 400, "application/json", "{\"error\":\"Invalid user id.\"}");
        }
    }

    static Map<String, String> parseForm(String body) {
        Map<String, String> form = new HashMap<>();
        if (body == null || body.isBlank()) {
            return form;
        }
        for (String pair : body.split("&")) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                try {
                    String key = URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8);
                    String value = URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
                    form.put(key, value);
                } catch (IllegalArgumentException e) {
                    // URLDecoder rejects malformed % escapes; report a
                    // clean 400 instead of letting the handler die.
                    throw new IllegalArgumentException("Malformed form data.");
                }
            }
        }
        return form;
    }

    /**
     * Parses limit/offset query parameters for GET /users. Returns
     * {limit, offset} with defaults applied and the limit clamped to
     * {@link #MAX_PAGE_LIMIT}; non-numeric or negative values are a
     * client error, not silently ignored.
     */
    static int[] parsePagination(String rawQuery) {
        int limit = DEFAULT_PAGE_LIMIT;
        int offset = 0;
        if (rawQuery == null || rawQuery.isBlank()) {
            return new int[] {limit, offset};
        }
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                continue;
            }
            String key = pair.substring(0, equals);
            String value = pair.substring(equals + 1);
            try {
                if ("limit".equals(key)) {
                    limit = Integer.parseInt(value);
                } else if ("offset".equals(key)) {
                    offset = Integer.parseInt(value);
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("limit and offset must be whole numbers.");
            }
        }
        if (limit < 1 || offset < 0) {
            throw new IllegalArgumentException("limit must be at least 1 and offset at least 0.");
        }
        return new int[] {Math.min(limit, MAX_PAGE_LIMIT), offset};
    }

    /** 405 responses must say which method the resource does accept. */
    private static void methodNotAllowed(HttpExchange exchange, String allowed)
            throws IOException {
        exchange.getResponseHeaders().set("Allow", allowed);
        send(exchange, 405, "text/plain", "Method not allowed");
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=UTF-8");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        if ("application/json".equals(contentType)) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
