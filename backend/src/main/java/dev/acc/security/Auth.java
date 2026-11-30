package dev.acc.security;

import dev.acc.common.ApiException;

/** Request-scoped access to the authenticated principal + authorization guards. */
public final class Auth {
    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private Auth() {}

    static void set(Principal p) { CURRENT.set(p); }
    static void clear() { CURRENT.remove(); }

    public static Principal current() {
        Principal p = CURRENT.get();
        return p == null ? Principal.SYSTEM : p;
    }

    public static Principal requireOperator() {
        Principal p = current();
        if (!p.isOperator()) throw ApiException.forbidden("FORBIDDEN", "Operator role required");
        return p;
    }

    public static Principal requireWrite() {
        Principal p = current();
        if (!p.canWrite()) throw ApiException.forbidden("FORBIDDEN", "Read-only token");
        return p;
    }

    private static final java.util.regex.Pattern PROJECT_ID = java.util.regex.Pattern.compile("^prj_[0-9a-z]{20}$");

    /**
     * Enforces project visibility on single objects. Objects of an invisible project answer NOT_FOUND-equivalent
     * PROJECT_FORBIDDEN; objects without a project (null) are only visible to unscoped principals.
     */
    public static void checkProject(String projectId) {
        Principal p = current();
        if (p.projects() == null) return;
        if (projectId == null || !p.projects().contains(projectId))
            throw ApiException.forbidden("PROJECT_FORBIDDEN", "Not visible with this token's project scope");
    }

    /**
     * SQL fragment restricting a project-id column to the caller's visible projects ("TRUE" when unrestricted).
     * Ids are validated against the server id format before inlining, so the fragment cannot carry injection.
     */
    public static String scope(String column) {
        // always padded with spaces: Java text blocks strip trailing whitespace at concatenation points
        Principal p = current();
        if (p.projects() == null) return " TRUE ";
        if (p.projects().isEmpty()) return " FALSE ";
        StringBuilder sb = new StringBuilder(" (").append(column).append(" IN (");
        boolean first = true;
        for (String id : p.projects()) {
            if (!PROJECT_ID.matcher(id).matches()) throw new IllegalStateException("invalid project id in scope");
            if (!first) sb.append(',');
            sb.append('\'').append(id).append('\'');
            first = false;
        }
        return sb.append(")) ").toString();
    }

    public static boolean unrestricted() { return current().projects() == null; }

    /** Operational views hide archived projects (their data stays queryable by explicit project filter). */
    public static String active(String column) {
        return " " + column + " IN (SELECT id FROM project WHERE status <> 'ARCHIVED') ";
    }

    public static Principal requireReviewer() {
        Principal p = current();
        if (!p.isHuman() || !p.isReviewer()) throw ApiException.forbidden("FORBIDDEN", "Human reviewer or operator role required");
        return p;
    }
}
