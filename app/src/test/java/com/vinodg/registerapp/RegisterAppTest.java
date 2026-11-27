package com.vinodg.registerapp;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit + HTTP tests for the register app. */
class RegisterAppTest {

    @Test
    void registerAcceptsValidUser() {
        UserStore store = new UserStore();
        User user = store.register("Vinod G", "vinod@example.com", "secret123");
        assertEquals(1, user.getId());
        assertEquals("Vinod G", user.getName());
        assertEquals("vinod@example.com", user.getEmail());
        assertEquals(1, store.count());
    }

    @Test
    void registerRejectsBlankName() {
        UserStore store = new UserStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.register("   ", "a@example.com", "secret123"));
    }

    @Test
    void registerRejectsInvalidEmail() {
        UserStore store = new UserStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod", "not-an-email", "secret123"));
    }

    @Test
    void registerRejectsShortPassword() {
        UserStore store = new UserStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod", "a@example.com", "short"));
    }

    @Test
    void registerRejectsDuplicateEmail() {
        UserStore store = new UserStore();
        store.register("Vinod", "a@example.com", "secret123");
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Other", "A@example.com", "secret123"));
    }

    @Test
    void userJsonNeverIncludesPasswordHash() {
        UserStore store = new UserStore();
        User user = store.register("Vinod", "a@example.com", "secret123");
        String json = user.toJson();
        assertTrue(json.contains("\"name\":\"Vinod\""));
        assertTrue(json.contains("\"email\":\"a@example.com\""));
        assertTrue(!json.contains("secret123"));
        assertTrue(!json.contains(user.getPasswordHash()));
    }

    @Test
    void passwordIsStoredAsHash() {
        UserStore store = new UserStore();
        User user = store.register("Vinod", "a@example.com", "secret123");
        assertNotNull(user.getPasswordHash());
        assertEquals(64, user.getPasswordHash().length());
        assertTrue(!user.getPasswordHash().equals("secret123"));
    }

    /**
     * Starts the real HTTP server on an ephemeral port and stops it again.
     * The full HTTP round-trip (health, register, list users) is verified
     * separately against the running app with curl — see README "Testing" —
     * because the JVM cannot open TCP connections in this sandbox
     * (the sandbox blocks Java TCP; curl to the same server works fine).
     */
    @Test
    void serverStartsAndBinds() throws IOException {
        RegisterApp app = new RegisterApp();
        com.sun.net.httpserver.HttpServer server = app.createServer(0);
        server.start();
        try {
            assertTrue(server.getAddress().getPort() > 0);
            assertEquals(0, app.getStore().count());
        } finally {
            server.stop(0);
        }
    }
}
