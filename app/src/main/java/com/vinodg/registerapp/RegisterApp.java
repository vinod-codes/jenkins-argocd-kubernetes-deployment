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
 *   <li>GET  /users     — registered users (no passwords, ever)</li>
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

    private final UserStore store = new UserStore();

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
            send(exchange, 405, "text/plain", "Method not allowed");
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
            send(exchange, 405, "text/plain", "Method not allowed");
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
            send(exchange, 405, "text/plain", "Method not allowed");
            return;
        }
        if (!"/register".equals(exchange.getRequestURI().getPath())) {
            send(exchange, 404, "text/plain", "Not found");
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
            send(exchange, 405, "text/plain", "Method not allowed");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        if ("/users".equals(path) || "/users/".equals(path)) {
            StringBuilder json = new StringBuilder("[");
            boolean first = true;
            for (User user : store.list()) {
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
