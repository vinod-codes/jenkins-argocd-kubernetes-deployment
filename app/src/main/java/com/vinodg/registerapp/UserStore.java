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
    // Length caps: the request body is already capped at 16 KB, but
    // hashing a near-16 KB password with 210k PBKDF2 iterations is
    // needless CPU work an attacker can trigger at will. 128 chars is
    // far beyond any real passphrase. Name and email caps keep stored
    // records sane (254 is the maximum length of an email address).
    static final int MAX_NAME_LENGTH = 100;
    static final int MAX_EMAIL_LENGTH = 254;
    static final int MAX_PASSWORD_LENGTH = 128;
    // The store is in memory, so it must be bounded: without a cap a
    // long-running pod would grow the maps until it runs out of
    // memory. Registrations past the cap are refused (503) rather
    // than evicting existing users.
    static final int MAX_USERS = 10_000;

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
    private final int maxUsers;

    public UserStore() {
        this(MAX_USERS);
    }

    /** Package-private so tests can exercise the cap without 10,000 hashes. */
    UserStore(int maxUsers) {
        this.maxUsers = maxUsers;
    }

    /**
     * Registers a user. Returns the created user, or throws
     * {@link IllegalArgumentException} with a plain-English reason.
     */
    public User register(String name, String email, String password) {
        // Normalise the stored name: control characters (newlines,
        // tabs, escape codes) and Unicode format characters (bidi
        // overrides, zero-width marks) must not survive into stored
        // records, JSON responses or log lines, where they enable
        // log forging and visual text reordering. Repeated internal
        // whitespace collapses to single spaces. Java's \s does not
        // match non-breaking or other Unicode spaces (a name pasted
        // from a web page often carries U+00A0), so those are listed
        // explicitly. The two joiners are kept: U+200C (zero-width
        // non-joiner) is part of correctly spelled Persian/Arabic
        // names, and U+200D (zero-width joiner) is what holds
        // multi-person emoji together — stripping either mangles a
        // real name instead of protecting the record. Other real
        // names are unchanged by this.
        // Unpaired surrogates (half of a truncated emoji) have no
        // valid UTF-8 encoding and must not be stored either; whole
        // pairs stay. U+2028/U+2029 (line/paragraph separators)
        // break lines like a newline but Java's \s misses them, so
        // they collapse to a space with the other Unicode spaces.
        String cleanName = name == null ? ""
                : name.replaceAll("\\p{Cntrl}+", " ")
                        .replaceAll("[\\p{Cf}&&[^\\u200C\\u200D]]+", "")
                        .replaceAll("(?<![\\uD800-\\uDBFF])[\\uDC00-\\uDFFF]"
                                + "|[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])", "")
                        .replaceAll("[\\s\\u00A0\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000]+", " ")
                        .trim();
        if (cleanName.isBlank()) {
            throw new IllegalArgumentException("Name is required.");
        }
        if (cleanName.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "Name must be at most " + MAX_NAME_LENGTH + " characters.");
        }
        // The local part (before the @) is capped at 64 characters by
        // RFC 5321; a longer one matches the regex but no mail server
        // will accept it, so it is rejected here instead of stored.
        if (email == null || email.trim().length() > MAX_EMAIL_LENGTH
                || !EMAIL_PATTERN.matcher(email.trim()).matches()
                || email.trim().split("@")[0].length() > 64
                || email.trim().split("@")[0].startsWith(".")
                || email.trim().split("@")[0].endsWith(".")
                || email.trim().contains("..")
                || hasInvalidDomainLabel(email.trim())) {
            throw new IllegalArgumentException("A valid email address is required.");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Password must be at most " + MAX_PASSWORD_LENGTH + " characters.");
        }
        if (users.size() >= maxUsers) {
            throw new IllegalStateException("Registration is temporarily unavailable.");
        }
        String cleanEmail = email.trim().toLowerCase();
        // Reserve the email atomically: a containsKey-then-put check lets two
        // concurrent registrations with the same email both slip through.
        // putIfAbsent makes exactly one of them win; the loser is rejected.
        long id = sequence.incrementAndGet();
        if (emailIndex.putIfAbsent(cleanEmail, id) != null) {
            throw new IllegalArgumentException("This email is already registered.");
        }
        User user = new User(id, cleanName, cleanEmail,
                hashPassword(password), Instant.now().toString());
        users.put(id, user);
        return user;
    }

    // Domain labels follow DNS rules: 1-63 characters each, and they
    // may not start or end with a hyphen. a@-example.com,
    // a@example-.com and a 64-character label all match the regex
    // above but are not deliverable addresses.
    private static boolean hasInvalidDomainLabel(String email) {
        int at = email.lastIndexOf('@');
        if (at < 0) {
            return false;
        }
        for (String label : email.substring(at + 1).split("\\.")) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-") || label.endsWith("-")) {
                return true;
            }
        }
        return false;
    }

    public User findById(long id) {
        return users.get(id);
    }

    public List<User> list() {
        return list(Integer.MAX_VALUE, 0);
    }

    /**
     * One page of users in registration order. The store holds up to
     * {@link #MAX_USERS} records, so /users must not serialize all of
     * them into a single response: callers page with limit/offset and
     * read the total from the X-Total-Count header.
     */
    public List<User> list(int limit, int offset) {
        // ConcurrentHashMap iteration order is unspecified, so sort by
        // id: /users then returns users in registration order instead
        // of an order that changes between calls.
        List<User> result = new ArrayList<>(users.values());
        result.sort(java.util.Comparator.comparingLong(User::getId));
        int from = Math.min(Math.max(offset, 0), result.size());
        int to = Math.min(from + Math.max(limit, 0), result.size());
        return new ArrayList<>(result.subList(from, to));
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
