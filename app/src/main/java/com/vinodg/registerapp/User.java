package com.vinodg.registerapp;

/**
 * A registered user. The password is never stored in plain text — only a
 * salted PBKDF2 hash is kept (see UserStore), and it is never returned
 * by the API.
 */
public final class User {

    private final long id;
    private final String name;
    private final String email;
    private final String passwordHash;
    private final String createdAt;

    public User(long id, String name, String email, String passwordHash, String createdAt) {
        this.id = id;
        this.name = name;
        this.email = email;
        this.passwordHash = passwordHash;
        this.createdAt = createdAt;
    }

    public long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    /** Public JSON view — never includes the password hash. */
    public String toJson() {
        return "{\"id\":" + id
                + ",\"name\":\"" + escape(name) + "\""
                + ",\"email\":\"" + escape(email) + "\""
                + ",\"createdAt\":\"" + escape(createdAt) + "\"}";
    }

    /**
     * Escapes a string for inclusion in JSON. Control characters must be
     * escaped too: a name containing a raw newline would otherwise
     * produce invalid JSON that strict parsers reject.
     */
    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
