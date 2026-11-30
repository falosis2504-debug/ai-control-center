"""Local evaluation of command rules delivered by the control plane (policy.commandRules).
Rules are cached so they keep applying when the control plane is unreachable."""
import json
import re

from . import config

RANK = {"ALLOW": 0, "ASK": 1, "DENY": 2}


def cache_rules(rules):
    if rules is None:
        return
    f = config.state_dir() / "command-rules.json"
    f.write_text(json.dumps(rules))


def cached_rules():
    f = config.state_dir() / "command-rules.json"
    try:
        return json.loads(f.read_text())
    except Exception:
        return []


def evaluate(command, rules):
    """Strictest matching rule wins. Returns (action, rule) or ("ALLOW", None)."""
    best = ("ALLOW", None)
    for r in rules or []:
        try:
            if re.search(r.get("pattern", "$^"), command or ""):
                a = r.get("action", "ASK")
                if RANK.get(a, 1) > RANK[best[0]]:
                    best = (a, r)
        except re.error:
            continue
    return best
