package dev.acc.security;

import java.util.Set;

/**
 * Authenticated caller. {@code projects} is the server-side visibility set: null = all projects (unscoped operator or
 * legacy unscoped token), otherwise only these project ids (token scope, or project memberships for non-operators).
 */
public record Principal(String id, String kind, String name, String role, String projectScope, Set<String> projects) {
    public Principal(String id, String kind, String name, String role, String projectScope) {
        this(id, kind, name, role, projectScope, projectScope == null ? null : Set.of(projectScope));
    }

    public boolean isOperator() { return "OPERATOR".equals(role); }
    public boolean isReviewer() { return "REVIEWER".equals(role) || isOperator(); }
    public boolean isAgent() { return "AGENT".equals(role); }
    public boolean canWrite() { return !"VIEWER".equals(role); }
    public boolean isHuman() { return "HUMAN".equals(kind); }
    public String authorType() { return "HUMAN".equals(kind) ? "HUMAN" : "AGENT"; }
    public boolean sees(String projectId) { return projects == null || (projectId != null && projects.contains(projectId)); }

    public static final Principal SYSTEM = new Principal("system", "COLLECTOR", "system", "OPERATOR", null, null);
}
