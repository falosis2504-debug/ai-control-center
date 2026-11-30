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

    /** Project-scoped tokens may only touch their own project. */
    public static void checkProject(String projectId) {
        Principal p = current();
        if (p.projectScope() != null && projectId != null && !p.projectScope().equals(projectId))
            throw ApiException.forbidden("PROJECT_FORBIDDEN", "Token is scoped to another project");
    }
}
