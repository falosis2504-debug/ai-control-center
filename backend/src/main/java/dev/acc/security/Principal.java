package dev.acc.security;

/** Authenticated caller. projectScope == null means all projects. */
public record Principal(String id, String kind, String name, String role, String projectScope) {
    public boolean isOperator() { return "OPERATOR".equals(role); }
    public boolean isAgent() { return "AGENT".equals(role); }
    public boolean canWrite() { return !"VIEWER".equals(role); }
    public String authorType() { return "HUMAN".equals(kind) ? "HUMAN" : "AGENT"; }

    public static final Principal SYSTEM = new Principal("system", "COLLECTOR", "system", "OPERATOR", null);
}
