"""Local session state shared by hooks, wrapper, collector and MCP server.

sessions/<key>.json  key = provider + provider session id
by-pid/<pid>.json    pid of the agent process -> session (lets the MCP server, a child of that process, find its session)
"""
import json
import os
import re
import time

from . import config


def _safe(s):
    return re.sub(r"[^A-Za-z0-9_.-]", "_", str(s))[:120]


def _write(path, data):
    tmp = path.with_suffix(".tmp%d" % os.getpid())
    tmp.write_text(json.dumps(data))
    tmp.replace(path)


def key(provider, provider_session_id):
    return _safe(provider) + "__" + _safe(provider_session_id)


def load(k):
    f = config.state_dir("sessions") / (k + ".json")
    if f.exists():
        try:
            return json.loads(f.read_text())
        except Exception:
            return None
    return None


def save(k, data):
    if data.get("pid") and "started" not in data:
        from .discovery import lifetime
        data["started"] = lifetime(data["pid"])
    data["updatedAt"] = time.time()
    _write(config.state_dir("sessions") / (k + ".json"), data)
    if data.get("pid"):
        _write(config.state_dir("by-pid") / ("%s.json" % data["pid"]), {"key": k, **{x: data.get(x) for x in ("sessionId", "agentId", "projectId")}})


def remove(k):
    data = load(k)
    (config.state_dir("sessions") / (k + ".json")).unlink(missing_ok=True)
    if data and data.get("pid"):
        if (by_pid(data["pid"]) or {}).get("key") == k:
            (config.state_dir("by-pid") / ("%s.json" % data["pid"])).unlink(missing_ok=True)


def all_sessions():
    out = []
    for f in config.state_dir("sessions").glob("*.json"):
        try:
            out.append((f.stem, json.loads(f.read_text())))
        except Exception:
            pass
    return out


def by_pid(pid):
    f = config.state_dir("by-pid") / ("%s.json" % pid)
    if f.exists():
        try:
            return json.loads(f.read_text())
        except Exception:
            return None
    return None
