"""`acc run` - Wrapper integration for any CLI agent (Codex, Gemini CLI, scripts...).

Registers a session, exports ACC_* env to the child, heartbeats while it runs, and reports the real exit code.
It observes process facts only; it does not read the child's output or claim the task is done.
"""
import os
import signal
import subprocess
import sys
import threading
import uuid

from . import config, envinfo, state
from .client import Client, ApiError
from .provenance import head as git_head


def run(provider, cmd, project=None, task=None, name=None, role=None, model=None, release_on_exit=False, client=None):
    cfg = config.load()
    client = client or Client(cfg, timeout=5)
    if not cmd:
        print("acc run: missing command after --", file=sys.stderr)
        return 2
    cwd = os.getcwd()
    psid = "wrap-" + uuid.uuid4().hex[:16]
    reg = {"provider": provider, "name": name or "%s@%s" % (provider, envinfo.host()["hostname"]), "host": envinfo.host(),
           "model": model, "role": role, "providerSessionId": psid, "cwd": cwd, "integrationLevel": "WRAPPER"}
    if project:
        reg["projectKey"] = project
    reg.update(envinfo.git(cwd))
    reg.update(envinfo.tmux())

    env = dict(os.environ)
    # register first (so the child gets ACC_SESSION_ID), then update pid after spawn
    try:
        r = client.tool("register_session", reg, retries=2)
    except (ConnectionError, ApiError) as e:
        print("acc run: control plane unavailable (%s); running untracked" % e, file=sys.stderr)
        return subprocess.call(cmd)
    sid, aid = r["sessionId"], r["agentId"]
    pid_project = None if r.get("projectId") in (None, "None") else r.get("projectId")
    env.update({"ACC_SESSION_ID": sid, "ACC_AGENT_ID": aid, "ACC_URL": cfg["url"]})
    if pid_project:
        env["ACC_PROJECT_ID"] = pid_project
    lease = None
    if task:
        try:
            c = client.tool("claim_task", {"taskId": task, "agentId": aid, "sessionId": sid})
            lease = c["leaseToken"]
            client.tool("start_task", {"taskId": task, "leaseToken": lease, "sessionId": sid})
            env.update({"ACC_TASK_ID": c["task"]["id"], "ACC_LEASE_TOKEN": lease})
        except ApiError as e:
            print("acc run: could not claim %s: %s" % (task, e), file=sys.stderr)

    base_commit = git_head(cwd)
    child = subprocess.Popen(cmd, env=env)
    k = state.key(provider, psid)
    state.save(k, {"provider": provider, "providerSessionId": psid, "sessionId": sid, "agentId": aid, "projectId": pid_project,
                   "pid": child.pid, "kind": "wrapper", "cwd": cwd})
    try:
        client.tool("register_session", {**reg, "agentId": aid, "pid": child.pid}, retries=0)
        if lease and base_commit:
            client.tool("record_git", {"sessionId": sid, "baseCommit": base_commit, "repo": reg.get("gitRepo"), "branch": reg.get("gitBranch")}, retries=0)
    except Exception:
        pass

    stop = threading.Event()
    cancelled = {"reason": None}

    def terminate(reason):
        """Enforce a cancel from the control plane on the real process: SIGTERM, then SIGKILL after a grace period."""
        cancelled["reason"] = reason
        print("acc run: stop requested by control plane (%s); terminating pid %d" % (reason, child.pid), file=sys.stderr)
        try:
            child.terminate()
            try:
                child.wait(float(cfg.get("stopGraceSeconds", 10)))
            except subprocess.TimeoutExpired:
                child.kill()
        except Exception:
            pass

    def beat():
        interval = float(cfg.get("heartbeatSeconds", 30))
        while not stop.wait(interval):
            try:
                r = client.tool("send_heartbeat", {"sessionId": sid, "processAlive": child.poll() is None}, retries=0)
                ctl = (r or {}).get("control") or {}
                if ctl.get("cancel") and child.poll() is None:
                    terminate(ctl.get("reason") or "cancel requested")
            except Exception:
                pass

    t = threading.Thread(target=beat, daemon=True)
    t.start()

    def forward(signum, _frame):
        try:
            child.send_signal(signum)
        except Exception:
            pass

    for s in (signal.SIGINT, signal.SIGTERM):
        signal.signal(s, forward)
    code = child.wait()
    stop.set()
    reason = "COMPLETED" if code == 0 else ("SIGNALLED" if code < 0 else "EXITED_NONZERO")
    if cancelled["reason"]:
        reason = "CANCELLED"   # the server confirms the pending cancel when the session ends (observed)
    try:
        hc = git_head(cwd)
        if lease and hc:
            client.tool("record_git", {"sessionId": sid, "headCommit": hc}, retries=0)
    except Exception:
        pass
    if lease and release_on_exit:
        try:
            client.tool("release_task", {"taskId": task, "leaseToken": lease, "reason": "wrapper exit %d" % code})
        except Exception:
            pass
    events = [client.envelope("session.ended", {"reason": reason, "exitCode": code}, sessionId=sid, agentId=aid, source="acc-wrapper")]
    client.send_events(events)
    state.remove(k)
    return code if code >= 0 else 128 - code
