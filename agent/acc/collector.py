"""Heartbeat known sessions and adopt running local CLI processes."""
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

import psutil

from . import config, discovery, envinfo, state
from .client import Client, ApiError


def adopt(client, row):
    psid = "local-" + row["identity"]
    payload = {"provider": row["provider"], "providerSessionId": psid, "host": envinfo.host(),
               "pid": row["pid"], "cwd": row["cwd"], "integrationLevel": "PROCESS",
               "timestamp": datetime.fromtimestamp(row["started"], timezone.utc).isoformat()}
    registered = client.tool("register_session", payload)
    key = state.key(row["provider"], psid)
    data = {**registered, "kind": "discovered", "provider": row["provider"],
            "pid": row["pid"], "started": row["started"], "providerSessionId": psid}
    state.save(key, data)
    return key, data


def sweep(client):
    out = {"discovered": 0, "heartbeats": 0, "ended": 0, "skipped": 0}
    try:
        client.flush_spool()
        try:
            rows = discovery.scan()
        except (OSError, psutil.Error, ValueError) as e:
            rows = []
            out["error"] = "프로세스 목록 조회 실패: %s" % e
        sessions = dict(state.all_sessions())
        linked = {}
        by_pid = {s["pid"]: k for k, s in sessions.items() if s.get("pid") and s.get("kind") != "discovered"}
        roots = None
        if rows and client.get("/api/v1/me").get("projects") is not None:
            roots = [Path(p["repoPath"]) for p in client.get("/api/v1/projects") if p.get("repoPath") and p.get("status") != "ARCHIVED"]
        for row in rows:
            if roots is not None and (not row["cwd"] or not any(Path(row["cwd"]).is_relative_to(r) for r in roots)):
                continue
            # Prefer the richer hook/wrapper session, including npm launcher parents.
            key = by_pid.get(row["pid"])
            if key is None and row.get("launcher"):
                key = by_pid.get(row["launcher"])
            known = sessions.get(key, {})
            if key and known.get("started") and known["started"] != discovery.lifetime(known["pid"]):
                key = None
            auto = state.key(row["provider"], "local-" + row["identity"])
            if key and auto in sessions:
                client.tool("close_session", {"sessionId": sessions[auto]["sessionId"], "reason": "ADAPTER_ATTACHED"})
                state.remove(auto)
                del sessions[auto]
            if key is None:
                key = auto
                if key not in sessions:
                    try:
                        key, sessions[key] = adopt(client, row)
                    except ApiError as e:
                        out["error"] = str(e)
                        continue
                    out["discovered"] += 1
            linked[key] = row
        for key, s in sessions.items():
            try:
                refresh(client, key, s, linked.get(key), out)
            except ApiError as e:
                if e.code == "NOT_FOUND":
                    state.remove(key)
                else:
                    out["error"] = str(e)
            except psutil.AccessDenied:
                out["error"] = "프로세스를 제어할 권한이 없습니다."
    except (ApiError, ConnectionError, OSError, psutil.Error, ValueError) as e:
        out["error"] = str(e)
    return out


def refresh(client, key, s, row, out):
    sid, pid = s.get("sessionId"), s.get("pid")
    if not sid or not pid:
        out["skipped"] += 1
        return
    started = discovery.lifetime(pid)
    if started is False:
        out["skipped"] += 1
        return
    if started is None or (s.get("started") and started != s["started"]):
        client.tool("close_session", {"sessionId": sid, "reason": "PROCESS_EXITED"}, retries=0)
        state.remove(key)
        out["ended"] += 1
        return
    args = {"sessionId": sid, "processAlive": True}
    if row:
        args["processIdentity"] = row["identity"]
    response = client.tool("send_heartbeat", args, retries=0)
    if response.get("ended"):
        state.remove(key)
    elif row and response.get("stopProcess") == row["identity"]:
        discovery.terminate(row)
    out["heartbeats"] += 1


def run(interval=None, once=False):
    cfg = config.load()
    client = Client(cfg, timeout=5)
    interval = float(cfg.get("heartbeatSeconds", 30)) if interval is None else interval
    if interval <= 0:
        raise SystemExit("수집 간격은 0보다 커야 합니다.")
    while True:
        result = sweep(client)
        if once:
            print(result)
            return int("error" in result)
        if result.get("error"):
            print("수집기: %s" % result["error"], file=sys.stderr)
        time.sleep(interval)
