package com.vinodg.registerapp;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * In-memory user store with validation. Kept deliberately small: the point of
 * this app is to give the CI/CD pipeline something real to build, test, scan
 * and deploy — not to be a production user service.
 */
public final class UserStore {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final int MIN_PASSWORD_LENGTH = 8;

    // Password hashing: PBKDF2-HMAC-SHA256 with a per-password random
    // salt. A plain fast hash (the old unsalted SHA-256) lets an attacker
    // test billions of guesses per second against a leaked store; the
    // iteration count makes each guess deliberately expensive. Stored
    // format: pbkdf2-sha256$<iterations>$<salt-base64>$<hash-base64>.
    private static final int PBKDF2_ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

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
                hashPassword(password), Instant.now().toString());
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

    static String hashPassword(String password) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = pbkdf2(password, salt, PBKDF2_ITERATIONS);
        Base64.Encoder encoder = Base64.getEncoder();
        return "pbkdf2-sha256$" + PBKDF2_ITERATIONS + "$"
                + encoder.encodeToString(salt) + "$"
                + encoder.encodeToString(hash);
    }

    /** Constant-time check of a password against a stored hash. */
    static boolean verifyPassword(String password, String storedHash) {
        if (password == null || storedHash == null) {
            return false;
        }
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4 || !"pbkdf2-sha256".equals(parts[0])) {
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = Base64.getDecoder().decode(parts[2]);
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            return MessageDigest.isEqual(expected, pbkdf2(password, salt, iterations));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    password.toCharArray(), salt, iterations, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 is not available on this JVM.", e);
        }
    }
}
