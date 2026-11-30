"""Host / git / tmux / process facts gathered locally (observed, not self-reported)."""
import getpass
import os
import platform
import socket
import sys
import subprocess

from . import __version__


def host():
    try:
        user = getpass.getuser()
    except Exception:
        user = os.environ.get("USER", "")
    return {"hostname": socket.gethostname(), "os": platform.system().lower() + "-" + platform.machine(),
            "user": user, "collectorVersion": __version__}


def _git(cwd, *args):
    try:
        out = subprocess.run(["git", "-C", cwd, *args], capture_output=True, text=True, timeout=2)
        return out.stdout.strip() if out.returncode == 0 else None
    except Exception:
        return None


def git(cwd):
    top = _git(cwd, "rev-parse", "--show-toplevel")
    if not top:
        return {}
    common = _git(cwd, "rev-parse", "--path-format=absolute", "--git-common-dir")
    info = {"gitBranch": _git(cwd, "rev-parse", "--abbrev-ref", "HEAD"),
            "gitRepo": _git(cwd, "config", "--get", "remote.origin.url") or top}
    if common and not common.startswith(top + "/"):
        info["gitWorktree"] = top          # linked worktree (common dir lives in another checkout)
    return {k: v for k, v in info.items() if v}


def tmux():
    pane = os.environ.get("TMUX_PANE")
    if not pane or not os.environ.get("TMUX"):
        return {}
    name = None
    try:
        out = subprocess.run(["tmux", "display-message", "-p", "-t", pane, "#S"], capture_output=True, text=True, timeout=2)
        name = out.stdout.strip() or None
    except Exception:
        pass
    return {"tmuxPane": pane, "tmuxSession": name}


def pid_alive(pid):
    if not pid:
        return None
    try:
        os.kill(int(pid), 0)
        # a killed process whose parent never reaps it is a zombie: treat as exited
        try:
            with open("/proc/%d/stat" % int(pid)) as f:
                if f.read().rsplit(")", 1)[1].split()[0] in ("Z", "X"):
                    return False
        except FileNotFoundError:
            if sys.platform.startswith("linux"):
                return False
        except Exception:
            pass
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except Exception:
        return None


def _proc_name(pid):
    try:
        with open("/proc/%d/comm" % pid) as f:
            return f.read().strip()
    except Exception:
        try:
            out = subprocess.run(["ps", "-o", "comm=", "-p", str(pid)], capture_output=True, text=True, timeout=1)
            return out.stdout.strip()
        except Exception:
            return ""


def _ppid(pid):
    try:
        with open("/proc/%d/stat" % pid) as f:
            return int(f.read().rsplit(")", 1)[1].split()[1])
    except Exception:
        try:
            out = subprocess.run(["ps", "-o", "ppid=", "-p", str(pid)], capture_output=True, text=True, timeout=1)
            return int(out.stdout.strip())
        except Exception:
            return None


def find_ancestor(names, start=None, max_depth=8):
    """Nearest ancestor process whose name contains one of `names` (e.g. the claude process that ran a hook)."""
    pid = start or os.getppid()
    for _ in range(max_depth):
        if not pid or pid <= 1:
            return None
        n = _proc_name(pid).lower()
        if any(x in n for x in names):
            return pid
        pid = _ppid(pid)
    return None
