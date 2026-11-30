package dev.acc.common;

import java.util.List;
import java.util.regex.Pattern;

/** Masks credentials before anything is persisted or logged. Applied to logs, event payloads and shared context. */
public final class SecretMasker {
    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("sk-ant-[A-Za-z0-9_\\-]{10,}"),
            Pattern.compile("sk-(proj-)?[A-Za-z0-9_\\-]{20,}"),
            Pattern.compile("gh[pousr]_[A-Za-z0-9]{20,}"),
            Pattern.compile("github_pat_[A-Za-z0-9_]{20,}"),
            Pattern.compile("AKIA[0-9A-Z]{16}"),
            Pattern.compile("AIza[0-9A-Za-z_\\-]{30,}"),
            Pattern.compile("xox[baprs]-[A-Za-z0-9\\-]{10,}"),
            Pattern.compile("eyJ[A-Za-z0-9_\\-]{10,}\\.[A-Za-z0-9_\\-]{10,}\\.[A-Za-z0-9_\\-]{10,}"),
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"));
    private static final Pattern KV = Pattern.compile(
            "(?i)((?:api[_-]?key|secret|password|passwd|token|authorization)\\s*[:=]\\s*[\"']?)(?:Bearer\\s+)?([^\\s\"',;]{6,})");
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._\\-]{12,}");

    private SecretMasker() {}

    public static String mask(String s) {
        if (s == null || s.isEmpty()) return s;
        String out = s;
        for (Pattern p : PATTERNS) out = p.matcher(out).replaceAll("[REDACTED]");
        out = BEARER.matcher(out).replaceAll("$1[REDACTED]");
        out = KV.matcher(out).replaceAll("$1[REDACTED]");
        return out;
    }

    public static boolean containsSecret(String s) {
        return s != null && !mask(s).equals(s);
    }
}
