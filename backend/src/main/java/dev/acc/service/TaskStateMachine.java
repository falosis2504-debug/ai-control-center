package dev.acc.service;

import java.util.Map;
import java.util.Set;

/** Allowed task status transitions. Kept separate from session/agent liveness on purpose. */
public final class TaskStateMachine {
    public static final Set<String> TERMINAL = Set.of("DONE", "CANCELLED");
    public static final Set<String> OPEN = Set.of("BACKLOG", "READY", "ASSIGNED", "RUNNING", "BLOCKED",
            "WAITING_APPROVAL", "WAITING_INPUT", "VERIFYING", "REVIEW", "FAILED");
    public static final Set<String> ALL = Set.of("BACKLOG", "READY", "ASSIGNED", "RUNNING", "BLOCKED",
            "WAITING_APPROVAL", "WAITING_INPUT", "VERIFYING", "REVIEW", "DONE", "FAILED", "CANCELLED");

    private static final Map<String, Set<String>> NEXT = Map.ofEntries(
            Map.entry("BACKLOG", Set.of("READY", "ASSIGNED", "RUNNING", "BLOCKED", "CANCELLED")),
            Map.entry("READY", Set.of("BACKLOG", "ASSIGNED", "RUNNING", "BLOCKED", "CANCELLED")),
            Map.entry("ASSIGNED", Set.of("READY", "RUNNING", "BLOCKED", "WAITING_APPROVAL", "WAITING_INPUT", "CANCELLED")),
            Map.entry("RUNNING", Set.of("READY", "BLOCKED", "WAITING_APPROVAL", "WAITING_INPUT", "VERIFYING", "REVIEW", "DONE", "FAILED", "CANCELLED")),
            // VERIFYING: agent reported completion; required checks (tests, scans, artifacts) are pending
            Map.entry("VERIFYING", Set.of("REVIEW", "DONE", "READY", "BLOCKED", "CANCELLED")),
            Map.entry("BLOCKED", Set.of("READY", "ASSIGNED", "RUNNING", "WAITING_APPROVAL", "WAITING_INPUT", "FAILED", "CANCELLED")),
            Map.entry("WAITING_APPROVAL", Set.of("RUNNING", "ASSIGNED", "READY", "BLOCKED", "CANCELLED")),
            Map.entry("WAITING_INPUT", Set.of("RUNNING", "ASSIGNED", "READY", "BLOCKED", "CANCELLED")),
            Map.entry("REVIEW", Set.of("DONE", "RUNNING", "FAILED", "READY", "CANCELLED")),
            Map.entry("FAILED", Set.of("READY", "BACKLOG", "CANCELLED")),
            // terminal states can only be reopened explicitly by an operator
            Map.entry("DONE", Set.of("READY")),
            Map.entry("CANCELLED", Set.of("BACKLOG")));

    private TaskStateMachine() {}

    public static boolean allowed(String from, String to) {
        return NEXT.getOrDefault(from, Set.of()).contains(to);
    }

    public static boolean requiresOperator(String from, String to) {
        return TERMINAL.contains(from) || "CANCELLED".equals(to);
    }
}
