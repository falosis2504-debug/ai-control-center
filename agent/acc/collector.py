"""`acc collect` - Local collector.

For every session started on this host (hooks or wrapper): heartbeat while its process is alive, and report
session.ended(PROCESS_EXITED, provenance OBSERVED) when the process is gone without a clean end. Also replays the
offline spool. Sessions with no known pid are left alone (their state is reported as UNKNOWN by the server).
"""
import sys
import time

from . import config, envinfo, state
from .client import Client, ApiError


def sweep(client):
    out = {"heartbeats": 0, "ended": 0, "skipped": 0}
    try:
        client.flush_spool()
    except ConnectionError:
        return {"error": "control plane unreachable"}
    for k, s in state.all_sessions():
        sid, pid = s.get("sessionId"), s.get("pid")
        if not sid or not pid:
            out["skipped"] += 1
            continue
        alive = envinfo.pid_alive(pid)
        try:
            if alive:
                r = client.tool("send_heartbeat", {"sessionId": sid, "processAlive": True}, retries=0)
                if r.get("ended"):
                    state.remove(k)
                out["heartbeats"] += 1
            elif alive is False:
                client.send_events([client.envelope("session.ended", {"reason": "PROCESS_EXITED", "pid": pid},
                                                    sessionId=sid, agentId=s.get("agentId"), source="acc-collector",
                                                    provenance="OBSERVED")])
                state.remove(k)
                out["ended"] += 1
        except ApiError as e:
            if e.code == "NOT_FOUND":
                state.remove(k)
        except ConnectionError:
            return {"error": "control plane unreachable", **out}
    return out


def run(interval=None, once=False):
    cfg = config.load()
    client = Client(cfg, timeout=5)
    interval = interval or float(cfg.get("heartbeatSeconds", 30))
    while True:
        r = sweep(client)
        if once:
            print(r)
            return 0
        if r.get("error"):
            print("collector: %s" % r["error"], file=sys.stderr)
        time.sleep(interval)
