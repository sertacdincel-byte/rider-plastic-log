package com.byteplugins.plasticlog.core;

/** {@code parent} is -1 for the first changeset; {@code time} is in milliseconds. */
public record Changeset(int id, String guid, int parent, String branch, String owner, long time, String comment) {
    static final int MAX_ID = 100_000_000;

    /** Starts with the changeset number, so the short hash Rider shows is the number. */
    public String hash() {
        return "%08d".formatted(id) + guid.replace("-", "");
    }

    /** The changeset number of a {@link #hash()}, or -1. */
    public static int idOf(String hash) {
        return hash.length() == 40 && hash.substring(0, 8).chars().allMatch(c -> c >= '0' && c <= '9') ? Integer.parseInt(hash.substring(0, 8)) : -1;
    }

    /** "1873", "cs:1873" or a hash; -1 for anything else. */
    public static int parse(String reference) {
        String s = reference.strip();
        if (s.length() == 40) return idOf(s);
        if (s.startsWith("cs:")) s = s.substring(3);
        return !s.isEmpty() && s.length() <= 8 && s.chars().allMatch(c -> c >= '0' && c <= '9') ? Integer.parseInt(s) : -1;
    }
}
