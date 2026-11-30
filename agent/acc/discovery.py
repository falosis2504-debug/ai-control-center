"""Discover interactive CLI processes owned by the collector's OS account."""
import hashlib
import os
import re
import socket
from pathlib import Path

import psutil

from . import config

NATIVE = {"claude": "claude-code", "codex": "codex", "gemini": "gemini-cli", "agy": "gravity"}
PACKAGES = {"@anthropic-ai/claude-code": "claude-code", "@openai/codex": "codex",
            "@google/gemini-cli": "gemini-cli"}
# Service processes are shared by multiple clients and are never session targets.
SERVICES = {"app-server", "exec-server", "completion", "mcp-server", "mcp", "serve", "server", "acp", "--acp",
            "--sdk-url", "--version", "-v", "--help", "-h", "login", "logout", "update"}


def configured_executables():
    mapping = config.load().get("discoveryExecutables", {})
    if not isinstance(mapping, dict):
        raise ValueError("discoveryExecutables 설정에는 실행 파일의 절대 경로와 공급자 ID를 입력하세요.")
    if any(not os.path.isabs(path) or not isinstance(provider, str) or not provider for path, provider in mapping.items()):
        raise ValueError("실행 파일은 절대 경로로, 공급자는 등록된 ID로 지정하세요.")
    return {os.path.normcase(os.path.realpath(path)): provider for path, provider in mapping.items()}


def classify(exe, argv, configured=None):
    if not exe or not argv:
        return None
    normalized = exe.replace("\\", "/").lower()
    if ("/contents/macos/" in normalized and "/codexcli.app/contents/macos/codex" not in normalized
            or "/anthropicclaude/" in normalized or "/windowsapps/claude" in normalized
            or any(a.startswith("--type=") for a in argv[1:])):
        return None
    name = Path(exe).name.lower().removesuffix(".exe")
    args = argv[1:]
    path = os.path.normcase(os.path.realpath(exe))
    provider = (configured or {}).get(path) or NATIVE.get(name)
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
    configured = configured_executables()
    found = {}
    for proc in psutil.process_iter() if processes is None else processes:
        try:
            with proc.oneshot():
                if not owned(proc) or proc.status() == psutil.STATUS_ZOMBIE:
                    continue
                exe = proc.exe()
                provider = classify(exe, proc.cmdline(), configured)
                if not provider:
                    continue
                try:
                    cwd = proc.cwd()
                except psutil.AccessDenied:
                    cwd = None
                found[proc.pid] = dict(pid=proc.pid, parent=proc.ppid(), identity=identity(proc),
                                       provider=provider, cwd=cwd, started=proc.create_time(),
                                       node_launcher=Path(exe).stem.lower() in ("node", "nodejs"))
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            continue
    # npm launchers can own a native CLI child. Control the worker, remember its
    # launcher PID for correlation with acc run, which launched the parent.
    parents = {p["parent"] for p in found.values() if p["parent"] in found
               and found[p["parent"]]["node_launcher"] and found[p["parent"]]["provider"] == p["provider"]
               and not p["node_launcher"]}
    for row in found.values():
        del row["node_launcher"]
        if row["parent"] in parents:
            row["launcher"] = row["parent"]
    return [p for pid, p in found.items() if pid not in parents]


def terminate(row):
    """Re-open immediately before signalling. psutil also checks PID reuse on terminate."""
    try:
        proc = psutil.Process(row["pid"])
        if (owned(proc) and identity(proc) == row["identity"]
                and classify(proc.exe(), proc.cmdline(), configured_executables()) == row["provider"]):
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
