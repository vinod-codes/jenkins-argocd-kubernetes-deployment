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
    void registerNormalisesNameWhitespaceAndControlCharacters() {
        // Newlines/tabs and bidi format marks in a name must not be
        // stored (log forging / visual reordering); repeated spaces
        // collapse to one.
        UserStore store = new UserStore();
        User user = store.register("  Vinod\n\t  G\u202E  ", "vinod@example.com", "secret123");
        assertEquals("Vinod G", user.getName());
        assertThrows(IllegalArgumentException.class,
                () -> store.register("\n\t\u202E", "b@example.com", "secret123"));
    }

    @Test
    void registerRejectsDotEdgeEmailLocalParts() {
        UserStore store = new UserStore();
        for (String bad : new String[] {".a@example.com", "a.@example.com", "a..b@example.com"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> store.register("Vinod", bad, "secret123"));
        }
        assertEquals(0, store.count());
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
        assertTrue(user.getPasswordHash().startsWith("pbkdf2-sha256$"));
        assertTrue(!user.getPasswordHash().equals("secret123"));
        assertTrue(UserStore.verifyPassword("secret123", user.getPasswordHash()));
        assertTrue(!UserStore.verifyPassword("wrong-password", user.getPasswordHash()));
    }

    @Test
    void samePasswordHashesDifferPerUser() {
        UserStore store = new UserStore();
        User first = store.register("Vinod", "a@example.com", "secret123");
        User second = store.register("Other", "b@example.com", "secret123");
        // Per-password random salt: identical passwords must not produce
        // identical stored hashes.
        assertTrue(!first.getPasswordHash().equals(second.getPasswordHash()));
    }

    @Test
    void userJsonEscapesControlCharacters() {
        // Control characters are normalised out of the stored name
        // (see registerNormalisesNameWhitespaceAndControlCharacters),
        // and JSON output still escapes quotes so a name can never
        // break out of its JSON string.
        UserStore store = new UserStore();
        User user = store.register("A\nB\t\"C\"", "a@example.com", "secret123");
        assertEquals("A B \"C\"", user.getName());
        String json = user.toJson();
        assertTrue(json.contains("A B \\\"C\\\""));
        assertTrue(!json.contains("A\nB"));
    }

    @Test
    void parseFormRejectsMalformedEscapes() {
        assertEquals("Vinod G", RegisterApp.parseForm("name=Vinod+G&email=a%40example.com").get("name"));
        assertThrows(IllegalArgumentException.class,
                () -> RegisterApp.parseForm("name=%ZZ"));
    }

    @Test
    void readBodyCapsOversizedBodies() throws IOException {
        byte[] small = RegisterApp.readBody(
                new java.io.ByteArrayInputStream("name=Vinod".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertNotNull(small);
        byte[] huge = new byte[RegisterApp.MAX_BODY_BYTES + 100];
        java.util.Arrays.fill(huge, (byte) 'x');
        assertEquals(null, RegisterApp.readBody(new java.io.ByteArrayInputStream(huge)));
    }

    @Test
    void concurrentDuplicateRegistrationsOnlyOneWins() throws InterruptedException {
        UserStore store = new UserStore();
        int threads = 10;
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(threads);
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger successes = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.List<Thread> workers = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    store.register("Vinod", "same@example.com", "secret123");
                    successes.incrementAndGet();
                } catch (IllegalArgumentException | InterruptedException ignored) {
                    // Expected for every loser: the email is already registered.
                }
            });
            workers.add(t);
            t.start();
        }
        ready.await();
        go.countDown();
        for (Thread t : workers) {
            t.join();
        }
        assertEquals(1, successes.get());
        assertEquals(1, store.count());
    }

    @Test
    void portParsingFallsBackToDefault() {
        assertEquals(8080, RegisterApp.parsePort(null));
        assertEquals(8080, RegisterApp.parsePort("   "));
        assertEquals(8080, RegisterApp.parsePort("not-a-port"));
        assertEquals(8080, RegisterApp.parsePort("0"));
        assertEquals(8080, RegisterApp.parsePort("70000"));
        assertEquals(8081, RegisterApp.parsePort("8081"));
        assertEquals(8081, RegisterApp.parsePort(" 8081 "));
    }

    @Test
    void registerRejectsOverlongNameAndPassword() {
        UserStore store = new UserStore();
        String longName = "x".repeat(UserStore.MAX_NAME_LENGTH + 1);
        assertThrows(IllegalArgumentException.class,
                () -> store.register(longName, "a@example.com", "secret123"));
        String longPassword = "x".repeat(UserStore.MAX_PASSWORD_LENGTH + 1);
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod G", "a@example.com", longPassword));
        String longEmail = "x".repeat(250) + "@example.com";
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod G", longEmail, "secret123"));
        assertEquals(0, store.count());
    }

    @Test
    void registerRefusesBeyondStoreCap() {
        UserStore store = new UserStore(2);
        store.register("One", "one@example.com", "secret123");
        store.register("Two", "two@example.com", "secret123");
        assertThrows(IllegalStateException.class,
                () -> store.register("Three", "three@example.com", "secret123"));
        assertEquals(2, store.count());
    }

    @Test
    void listReturnsUsersInRegistrationOrder() {
        UserStore store = new UserStore();
        store.register("First", "first@example.com", "secret123");
        store.register("Second", "second@example.com", "secret123");
        store.register("Third", "third@example.com", "secret123");
        java.util.List<User> users = store.list();
        assertEquals(3, users.size());
        assertEquals("first@example.com", users.get(0).getEmail());
        assertEquals("second@example.com", users.get(1).getEmail());
        assertEquals("third@example.com", users.get(2).getEmail());
    }

    @Test
    void rateLimiterAllowsUpToTheLimitThenBlocks() {
        RegisterApp.RegistrationRateLimiter limiter =
                new RegisterApp.RegistrationRateLimiter(3, 60_000);
        long now = 1_000_000L;
        assertEquals(0, limiter.tryAcquire("10.0.0.1", now));
        assertEquals(0, limiter.tryAcquire("10.0.0.1", now));
        assertEquals(0, limiter.tryAcquire("10.0.0.1", now));
        // Fourth attempt in the window is blocked with a retry delay.
        assertTrue(limiter.tryAcquire("10.0.0.1", now) >= 1);
        // A different address has its own window.
        assertEquals(0, limiter.tryAcquire("10.0.0.2", now));
        // After the window passes, the first address may register again.
        assertEquals(0, limiter.tryAcquire("10.0.0.1", now + 60_000));
    }

    @Test
    void paginationDefaultsClampsAndRejectsBadValues() {
        assertEquals(RegisterApp.DEFAULT_PAGE_LIMIT, RegisterApp.parsePagination(null)[0]);
        assertEquals(0, RegisterApp.parsePagination(null)[1]);
        int[] page = RegisterApp.parsePagination("limit=10&offset=20");
        assertEquals(10, page[0]);
        assertEquals(20, page[1]);
        // Oversized limits clamp instead of dumping the whole store.
        assertEquals(RegisterApp.MAX_PAGE_LIMIT,
                RegisterApp.parsePagination("limit=99999")[0]);
        assertThrows(IllegalArgumentException.class,
                () -> RegisterApp.parsePagination("limit=abc"));
        assertThrows(IllegalArgumentException.class,
                () -> RegisterApp.parsePagination("limit=0"));
        assertThrows(IllegalArgumentException.class,
                () -> RegisterApp.parsePagination("offset=-1"));
    }

    @Test
    void userListPagesInRegistrationOrder() {
        UserStore store = new UserStore();
        store.register("One", "one@example.com", "secret123");
        store.register("Two", "two@example.com", "secret123");
        store.register("Three", "three@example.com", "secret123");
        assertEquals(2, store.list(2, 0).size());
        assertEquals("one@example.com", store.list(2, 0).get(0).getEmail());
        assertEquals(1, store.list(2, 2).size());
        assertEquals("three@example.com", store.list(2, 2).get(0).getEmail());
        assertEquals(0, store.list(2, 99).size());
    }

    @Test
    void rejectsHyphenEdgeDomainLabels() {
        UserStore store = new UserStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod", "vinod@-example.com", "secret123"));
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod", "vinod@example-.com", "secret123"));
        assertEquals(0, store.count());
    }

    @Test
    void rejectsOverlongDomainLabels() {
        // DNS labels are at most 63 characters; a 64-character label
        // matches the email regex but is not a deliverable address.
        UserStore store = new UserStore();
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod",
                        "vinod@" + "a".repeat(64) + ".com", "secret123"));
        assertEquals(0, store.count());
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

    @Test
    void registerNormalisesNonBreakingSpacesInName() {
        // A name pasted from a web page often carries U+00A0 instead
        // of a plain space; Java's \s does not match it, so without
        // explicit handling it would be stored as-is.
        UserStore store = new UserStore();
        User user = store.register("\u00A0Vinod\u00A0\u00A0G\u00A0", "vinod@example.com", "secret123");
        assertEquals("Vinod G", user.getName());
        assertThrows(IllegalArgumentException.class,
                () -> store.register("\u00A0\u3000", "b@example.com", "secret123"));
    }

    @Test
    void registerRejectsOverlongEmailLocalPart() {
        // RFC 5321 caps the local part (before the @) at 64
        // characters. A 65-character one matches the address regex
        // but no mail server will accept it, so registration refuses
        // it; exactly 64 characters is still accepted.
        UserStore store = new UserStore();
        String local64 = "a".repeat(64);
        assertThrows(IllegalArgumentException.class,
                () -> store.register("Vinod G", local64 + "a@example.com", "secret123"));
        User user = store.register("Vinod G", local64 + "@example.com", "secret123");
        assertEquals(local64 + "@example.com", user.getEmail());
    }

    @Test
    void registerKeepsJoinerCharactersInName() {
        // U+200C (zero-width non-joiner) is part of correctly spelled
        // Persian/Arabic names and U+200D (zero-width joiner) holds
        // multi-person emoji together, so both survive normalisation;
        // U+202E (right-to-left override) must still be stripped.
        UserStore store = new UserStore();
        User user = store.register("A\u200CB \uD83D\uDC68\u200D\uD83D\uDC69\u202E",
                "joiner@example.com", "secret123");
        assertEquals("A\u200CB \uD83D\uDC68\u200D\uD83D\uDC69", user.getName());
    }

    @Test
    void registerStripsUnpairedSurrogatesAndLineSeparatorsInName() {
        // Half of a surrogate pair (a truncated emoji) has no valid
        // UTF-8 encoding and must not be stored; U+2028/U+2029 break
        // lines like a newline but Java's \s misses them, so they
        // collapse to a plain space. Whole emoji stay.
        UserStore store = new UserStore();
        User user = store.register("Vinod\uD83D\u2028G \uD83D\uDC68",
                "surrogate@example.com", "secret123");
        assertEquals("Vinod G \uD83D\uDC68", user.getName());
    }
}
