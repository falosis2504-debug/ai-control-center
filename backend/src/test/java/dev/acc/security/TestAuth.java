package dev.acc.security;

/** Test helper: act as a given principal (Auth.set is package-private on purpose). */
public final class TestAuth {
    private TestAuth() {}
    public static final Principal OPERATOR = new Principal("usr_test_op", "HUMAN", "tester", "OPERATOR", null);
    public static final Principal AGENT = new Principal("usr_test_agent", "AGENT", "agent-token", "AGENT", null);
    public static final Principal CI = new Principal("usr_test_ci", "COLLECTOR", "ci-runner", "AGENT", null);
    public static final Principal AGENT_AS_OPERATOR = new Principal("usr_test_bad", "AGENT", "rogue", "OPERATOR", null);
    public static void as(Principal p) { Auth.set(p); }
    public static void clear() { Auth.clear(); }
}
