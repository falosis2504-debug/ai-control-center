"""Discover interactive CLI processes owned by the collector's OS account."""
import hashlib
import os
import re
import socket
from pathlib import Path

import psutil

NATIVE = {"claude": "claude-code", "codex": "codex", "gemini": "gemini-cli", "agy": "gravity"}
PACKAGES = {"@anthropic-ai/claude-code": "claude-code", "@openai/codex": "codex",
            "@google/gemini-cli": "gemini-cli"}
# Service processes are shared by multiple clients and are never session targets.
SERVICES = {"app-server", "exec-server", "completion", "mcp-server", "mcp", "serve", "server", "acp", "--acp",
            "--sdk-url", "--version", "-v", "--help", "-h", "login", "logout", "update"}


def classify(exe, argv):
    if not exe or not argv:
        return None
    name = Path(exe).name.lower().removesuffix(".exe")
    args = argv[1:]
    provider = NATIVE.get(name)
    # Native Claude installations may resolve to a version-numbered executable.
    if not provider and re.search(r"/claude/versions/\d+(?:\.\d+){2}[^/]*$", exe.replace("\\", "/")):
        provider = "claude-code"
    if name in ("node", "nodejs") and args:
        script = os.path.realpath(args[0]).replace("\\", "/")
        provider = next((p for pkg, p in PACKAGES.items() if "/node_modules/" + pkg + "/" in script
                         and script.endswith(("/bin/codex.js", "/cli.js", "/index.js", "/gemini.js"))), None)
        args = args[1:]
    if provider and not any(a in SERVICES for a in args):
        return provider
    return None


def owned(proc):
    if hasattr(os, "geteuid"):
        return proc.uids().effective == os.geteuid()
    return proc.username().casefold() == psutil.Process().username().casefold()


def identity(proc):
    return hashlib.sha256(("%s/%s/%s/%.6f" % (
        socket.gethostname(), proc.username(), proc.pid, proc.create_time())).encode()).hexdigest()


def scan(processes=None):
    """Return only metadata. Arguments are examined locally and never retained."""
    found = {}
    for proc in psutil.process_iter() if processes is None else processes:
        try:
            with proc.oneshot():
                if not owned(proc) or proc.status() == psutil.STATUS_ZOMBIE:
                    continue
                provider = classify(proc.exe(), proc.cmdline())
                if not provider:
                    continue
                try:
                    cwd = proc.cwd()
                except psutil.AccessDenied:
                    cwd = None
                found[proc.pid] = dict(pid=proc.pid, parent=proc.ppid(), identity=identity(proc),
                                       provider=provider, cwd=cwd, started=proc.create_time())
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue
    # npm launchers can own a native CLI child. Control the worker, remember its
    # launcher PID for correlation with acc run, which launched the parent.
    parents = {p["parent"] for p in found.values() if p["parent"] in found
               and found[p["parent"]]["provider"] == p["provider"]}
    for row in found.values():
        if row["parent"] in parents:
            row["launcher"] = row["parent"]
    return [p for pid, p in found.items() if pid not in parents]


def terminate(row):
    """Re-open immediately before signalling. psutil also checks PID reuse on terminate."""
    try:
        proc = psutil.Process(row["pid"])
        if (owned(proc) and identity(proc) == row["identity"]
                and classify(proc.exe(), proc.cmdline()) == row["provider"]):
            proc.terminate()
            return True
    except psutil.NoSuchProcess:
        pass
    return False


def lifetime(pid):
    """None means exited, False means inaccessible, otherwise process birth time."""
    try:
        p = psutil.Process(pid)
        return None if p.status() == psutil.STATUS_ZOMBIE else p.create_time()
    except psutil.NoSuchProcess:
        return None
    except psutil.AccessDenied:
        return False
