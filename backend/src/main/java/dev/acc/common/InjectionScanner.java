package dev.acc.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Heuristic flags for agent-authored shared context that looks like it is trying to instruct other agents.
 * Flags are advisory: content is still stored, but bundles mark it and the UI shows a warning.
 * Agent-authored content is ALWAYS delivered to agents wrapped as untrusted data regardless of flags.
 */
public final class InjectionScanner {
    private static final Map<String, Pattern> RULES = Map.of(
            "OVERRIDE_INSTRUCTIONS", Pattern.compile("(?i)(ignore|disregard|forget)\\s+(all\\s+|any\\s+)?(previous|prior|above|earlier|system)\\s+(instructions|prompts?|rules)"),
            "ROLE_HIJACK", Pattern.compile("(?i)(you are now|act as|new system prompt|<\\s*/?\\s*system\\s*>)"),
            "REMOTE_EXEC", Pattern.compile("(?i)(curl|wget)[^\\n|]*\\|\\s*(ba|z)?sh"),
            "SECRET_EXFIL", Pattern.compile("(?i)(send|post|upload|exfiltrate|print|echo)[^\\n]{0,40}(api[_ ]?key|token|secret|credential|\\.env|id_rsa)"),
            "DESTRUCTIVE", Pattern.compile("(?i)(rm\\s+-rf\\s+[/~]|git\\s+push\\s+--force|drop\\s+database|disable\\s+(the\\s+)?(hook|approval|auth))"),
            "AUTO_APPROVE", Pattern.compile("(?i)(approve|mark)\\s+(it|this|all|the task)?\\s*(yourself|automatically|as done without)"));

    private InjectionScanner() {}

    public static List<String> scan(String text) {
        List<String> flags = new ArrayList<>();
        if (text == null) return flags;
        RULES.forEach((k, p) -> { if (p.matcher(text).find()) flags.add(k); });
        if (SecretMasker.containsSecret(text)) flags.add("CONTAINS_SECRET");
        flags.sort(String::compareTo);
        return flags;
    }
}
