package com.vinodg.registerapp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * In-memory user store with validation. Kept deliberately small: the point of
 * this app is to give the CI/CD pipeline something real to build, test, scan
 * and deploy — not to be a production user service.
 */
public final class UserStore {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final int MIN_PASSWORD_LENGTH = 8;

    private final ConcurrentHashMap<Long, User> users = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> emailIndex = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong(0);

    /**
     * Registers a user. Returns the created user, or throws
     * {@link IllegalArgumentException} with a plain-English reason.
     */
    public User register(String name, String email, String password) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Name is required.");
        }
        if (email == null || !EMAIL_PATTERN.matcher(email.trim()).matches()) {
            throw new IllegalArgumentException("A valid email address is required.");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        String cleanEmail = email.trim().toLowerCase();
        // Reserve the email atomically: a containsKey-then-put check lets two
        // concurrent registrations with the same email both slip through.
        // putIfAbsent makes exactly one of them win; the loser is rejected.
        long id = sequence.incrementAndGet();
        if (emailIndex.putIfAbsent(cleanEmail, id) != null) {
            throw new IllegalArgumentException("This email is already registered.");
        }
        User user = new User(id, name.trim(), cleanEmail,
                sha256(password), Instant.now().toString());
        users.put(id, user);
        return user;
    }

    public User findById(long id) {
        return users.get(id);
    }

    public List<User> list() {
        return new ArrayList<>(users.values());
    }

    public int count() {
        return users.size();
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available on this JVM.", e);
        }
    }
}
