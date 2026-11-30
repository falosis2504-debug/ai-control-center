"""Register/unregister provider hooks without clobbering user settings.

Claude Code: merges `acc hook claude` entries into settings.json (user: ~/.claude/settings.json, project:
./.claude/settings.json). A timestamped backup is written before any change; uninstall removes only our entries.
"""
import json
import shutil
import time
from pathlib import Path

HOOK_EVENTS = ["SessionStart", "UserPromptSubmit", "PreToolUse", "PostToolUse", "Notification", "Stop", "SubagentStop",
               "PreCompact", "SessionEnd"]
MARKER = "acc hook claude"


def claude_settings_path(scope="user", base=None):
    if scope == "project":
        return Path(base or ".").resolve() / ".claude" / "settings.json"
    return Path.home() / ".claude" / "settings.json"


def _load(p):
    if not p.exists():
        return {}
    txt = p.read_text().strip()
    return json.loads(txt) if txt else {}


def _backup(p):
    if p.exists():
        b = p.with_name(p.name + ".acc-backup-" + time.strftime("%Y%m%d%H%M%S"))
        shutil.copy2(p, b)
        return b
    return None


def install_claude(command="acc hook claude", scope="user", base=None, timeout=10):
    p = claude_settings_path(scope, base)
    data = _load(p)                         # raises on invalid JSON -> we never overwrite a file we can't parse
    hooks = data.setdefault("hooks", {})
    added = []
    for ev in HOOK_EVENTS:
        groups = hooks.setdefault(ev, [])
        if any(MARKER in h.get("command", "") for g in groups for h in g.get("hooks", [])):
            continue
        entry = {"hooks": [{"type": "command", "command": command, "timeout": timeout}]}
        if ev in ("PreToolUse", "PostToolUse"):
            entry["matcher"] = "*"
        groups.append(entry)
        added.append(ev)
    backup = None
    if added:
        backup = _backup(p)
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(json.dumps(data, indent=2) + "\n")
    return {"settings": str(p), "added": added, "backup": str(backup) if backup else None}


def uninstall_claude(scope="user", base=None):
    p = claude_settings_path(scope, base)
    if not p.exists():
        return {"settings": str(p), "removed": 0}
    data = _load(p)
    removed = 0
    hooks = data.get("hooks", {})
    for ev in list(hooks.keys()):
        new_groups = []
        for g in hooks[ev]:
            hs = [h for h in g.get("hooks", []) if MARKER not in h.get("command", "")]
            removed += len(g.get("hooks", [])) - len(hs)
            if hs:
                new_groups.append({**g, "hooks": hs})
        if new_groups:
            hooks[ev] = new_groups
        else:
            del hooks[ev]
    if not hooks and "hooks" in data:
        del data["hooks"]
    backup = None
    if removed:
        backup = _backup(p)
        p.write_text(json.dumps(data, indent=2) + "\n")
    return {"settings": str(p), "removed": removed, "backup": str(backup) if backup else None}
