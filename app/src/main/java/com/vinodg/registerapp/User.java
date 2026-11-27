package com.vinodg.registerapp;

/**
 * A registered user. The password is never stored in plain text — only its
 * SHA-256 hash is kept, and it is never returned by the API.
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

    static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
