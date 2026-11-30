"""Observed evidence collected on the workstation:
  acc verify  - run a check command, record exit code / duration / commit as an OBSERVED verification
  acc deps    - diff dependency manifests against a base commit; licenses from installed metadata when available
  acc scan-extensions - inventory skills / plugins / MCP servers / hooks by content hash (no secret values sent)
"""
import hashlib
import json
import os
import re
import subprocess
import sys
import time
import uuid
from pathlib import Path

from . import envinfo
from .client import Client, ApiError
from .common import SecretMask


def git(cwd, *args):
    try:
        p = subprocess.run(["git", "-C", cwd, *args], capture_output=True, text=True, timeout=10)
        return p.stdout if p.returncode == 0 else None
    except Exception:
        return None


def head(cwd):
    h = git(cwd, "rev-parse", "HEAD")
    return h.strip() if h else None


# ------------------------------------------------------------------ verify
def verify(task, kind, cmd, client=None, tail_lines=5):
    client = client or Client(timeout=15)
    cwd = os.getcwd()
    t0 = time.time()
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    tail = []
    for line in p.stdout:
        sys.stdout.write(line)
        tail.append(line.rstrip("\n"))
        tail = tail[-tail_lines:]
    code = p.wait()
    dur = int((time.time() - t0) * 1000)
    status = "PASSED" if code == 0 else "FAILED"
    summary = SecretMask.mask(" | ".join(x for x in tail if x.strip())[-400:]) or ("exit %d" % code)
    body = {"taskId": task, "kind": kind, "status": status, "provenance": "OBSERVED", "source": "acc-verify",
            "command": SecretMask.mask(" ".join(cmd))[:500], "exitCode": code, "durationMs": dur, "commit": head(cwd),
            "summary": summary, "sourceRef": "accv-" + uuid.uuid4().hex,
            "evidence": {"cwd": cwd, "host": envinfo.host()["hostname"], "dirty": bool((git(cwd, "status", "--porcelain") or "").strip())}}
    if os.environ.get("ACC_SESSION_ID"):
        body["sessionId"] = os.environ["ACC_SESSION_ID"]
    try:
        r = client.tool("record_verification", body, retries=2)
        print("acc verify: %s %s recorded (%s) -> task status %s" % (kind, status, r["id"], _task_status(client, task)), file=sys.stderr)
    except (ApiError, ConnectionError) as e:
        print("acc verify: result NOT recorded: %s" % e, file=sys.stderr)
    return code


def _task_status(client, task):
    try:
        return client.tool("get_task", {"taskId": task}, retries=0)["status"]
    except Exception:
        return "?"


# ------------------------------------------------------------------ dependency diff
def _npm(text):
    try:
        d = json.loads(text)
    except Exception:
        return {}
    out = {}
    for sec in ("dependencies", "devDependencies", "optionalDependencies"):
        out.update(d.get(sec) or {})
    return out


def _pip(text):
    out = {}
    for line in text.splitlines():
        line = line.split("#", 1)[0].strip()
        m = re.match(r"^([A-Za-z0-9_.\-\[\]]+)\s*([=<>!~]=?.*)?$", line)
        if m and not line.startswith("-"):
            out[m.group(1).split("[")[0].lower()] = (m.group(2) or "").strip()
    return out


def _maven(text):
    out = {}
    for m in re.finditer(r"<dependency>\s*<groupId>([^<]+)</groupId>\s*<artifactId>([^<]+)</artifactId>(?:\s*<version>([^<]+)</version>)?", text):
        out["%s:%s" % (m.group(1).strip(), m.group(2).strip())] = (m.group(3) or "").strip()
    return out


def _gomod(text):
    out = {}
    for m in re.finditer(r"^\s*([\w./\-]+)\s+(v[\w.\-+]+)", text, re.M):
        if "." in m.group(1).split("/")[0]:
            out[m.group(1)] = m.group(2)
    return out


MANIFESTS = {"package.json": ("npm", _npm), "requirements.txt": ("pypi", _pip), "pom.xml": ("maven", _maven), "go.mod": ("go", _gomod)}


def _license(eco, name, root):
    """License from locally installed package metadata (VERIFIED_LOCAL), else UNKNOWN. Never guessed."""
    try:
        if eco == "npm":
            f = Path(root) / "node_modules" / name / "package.json"
            if f.exists():
                lic = json.loads(f.read_text()).get("license")
                if isinstance(lic, dict):
                    lic = lic.get("type")
                if lic:
                    return lic, "VERIFIED_LOCAL"
        if eco == "pypi":
            from importlib import metadata
            md = metadata.metadata(name)
            lic = md.get("License-Expression") or md.get("License")
            if lic and lic.strip() and lic.strip().upper() != "UNKNOWN":
                return lic.strip()[:80], "VERIFIED_LOCAL"
    except Exception:
        pass
    return None, "UNKNOWN"


def diff_dependencies(root, base):
    changes = []
    for rel in sorted(set(subprocess.run(["git", "-C", root, "ls-files"], capture_output=True, text=True).stdout.split("\n"))):
        fname = os.path.basename(rel)
        if fname not in MANIFESTS or "node_modules" in rel:
            continue
        eco, parse = MANIFESTS[fname]
        old = parse(git(root, "show", "%s:%s" % (base, rel)) or "") if base else {}
        try:
            new = parse((Path(root) / rel).read_text())
        except Exception:
            new = {}
        for name in sorted(set(old) | set(new)):
            o, n = old.get(name), new.get(name)
            if o == n:
                continue
            change = "ADDED" if o is None else "REMOVED" if n is None else "UPDATED"
            lic, src = _license(eco, name, Path(root) / os.path.dirname(rel)) if change != "REMOVED" else (None, "UNKNOWN")
            changes.append({"ecosystem": eco, "name": name, "oldVersion": o, "newVersion": n, "change": change,
                            "license": lic, "licenseSource": src, "manifest": rel})
    return changes


def deps(task, base=None, client=None, dry_run=False):
    client = client or Client(timeout=15)
    root = (git(os.getcwd(), "rev-parse", "--show-toplevel") or os.getcwd()).strip()
    if not base:
        try:
            runs = client.tool("get_task", {"taskId": task}, retries=0).get("runs") or []
            base = next((r.get("baseCommit") for r in runs if r.get("baseCommit")), None)
        except Exception:
            base = None
    base = base or "HEAD"
    changes = diff_dependencies(root, base)
    print(json.dumps({"base": base, "changes": changes}, indent=2))
    if changes and not dry_run:
        r = client.tool("record_dependencies", {"taskId": task, "changes": changes, "baseCommit": base, "provenance": "OBSERVED"}, retries=1)
        print("recorded %s dependency change(s)" % r.get("recorded"), file=sys.stderr)
    return 0


# ------------------------------------------------------------------ extension inventory
def _sha(data):
    return hashlib.sha256(data if isinstance(data, bytes) else data.encode()).hexdigest()


def _frontmatter(text):
    m = re.match(r"^---\n(.*?)\n---", text, re.S)
    meta = {}
    if m:
        for line in m.group(1).splitlines():
            if ":" in line:
                k, v = line.split(":", 1)
                meta[k.strip()] = v.strip().strip('"')
    return meta


def scan_extensions(home=None, project=None):
    home = Path(home or Path.home())
    items = []
    roots = [(home / ".claude" / "skills", "user"), (home / ".claude" / "plugins", "plugin")]
    if project:
        roots.append((Path(project) / ".claude" / "skills", "project"))
    for root, origin in roots:
        if not root.exists():
            continue
        for skill in root.rglob("SKILL.md"):
            try:
                text = skill.read_text(errors="replace")
            except Exception:
                continue
            meta = _frontmatter(text)
            name = meta.get("name") or skill.parent.name
            # hash the whole skill directory listing + SKILL.md so added scripts also change the hash
            files = sorted(p for p in skill.parent.rglob("*") if p.is_file())[:200]
            h = _sha("\n".join("%s:%s" % (p.relative_to(skill.parent), _sha(p.read_bytes())) for p in files))
            # identity = name + location: the same skill name can exist in several plugins/directories
            items.append({"kind": "PLUGIN" if origin == "plugin" else "SKILL", "name": name, "providerScope": "claude-code@" + _sha(str(skill.parent))[:10],
                          "version": meta.get("version"), "contentHash": h, "location": str(skill.parent), "source": origin,
                          "description": (meta.get("description") or "")[:300],
                          "permissions": [x.strip() for x in meta.get("allowed-tools", "").split(",") if x.strip()]})
    # MCP servers: command/args/url are hashed; env VALUES are never read into the report (names only)
    cfgs = [home / ".claude.json"] + ([Path(project) / ".mcp.json"] if project else [])
    for cfg in cfgs:
        try:
            servers = json.loads(cfg.read_text()).get("mcpServers") or {}
        except Exception:
            continue
        for name, spec in servers.items():
            safe = {k: spec.get(k) for k in ("type", "command", "args", "url")}
            items.append({"kind": "MCP_SERVER", "name": "mcp:" + name, "providerScope": "claude-code", "contentHash": _sha(json.dumps(safe, sort_keys=True)),
                          "location": str(cfg), "source": "mcp-config",
                          "permissions": ["env:" + k for k in sorted((spec.get("env") or {}).keys())],
                          "description": SecretMask.mask(" ".join(str(x) for x in [safe.get("command") or safe.get("url")] + list(safe.get("args") or [])))[:300]})
    settings = home / ".claude" / "settings.json"
    try:
        hooks = json.loads(settings.read_text()).get("hooks") or {}
        for ev, groups in hooks.items():
            for g in groups:
                for h in g.get("hooks", []):
                    cmd = h.get("command", "")
                    items.append({"kind": "HOOK", "name": "hook:%s:%s" % (ev, _sha(cmd)[:8]), "providerScope": "claude-code",
                                  "contentHash": _sha(cmd), "location": str(settings), "source": "settings.json",
                                  "description": SecretMask.mask(cmd)[:300]})
    except Exception:
        pass
    return items


def report_extensions(client=None, home=None, project=None, dry_run=False):
    items = scan_extensions(home, project)
    if dry_run:
        print(json.dumps(items, indent=2))
        return 0
    client = client or Client(timeout=15)
    r = client.tool("report_extensions", {"items": items}, retries=1)
    print("inventory: %d item(s), %s new, %s changed (changed items need re-review)" % (len(items), r["discovered"], r["changed"]))
    return 0
