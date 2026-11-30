"""Config: ~/.acc/config.json (0600) overridden by env ACC_URL / ACC_TOKEN / ACC_HOME."""
import json
import os
from pathlib import Path


def home() -> Path:
    return Path(os.environ.get("ACC_HOME") or (Path.home() / ".acc"))


def state_dir(*parts) -> Path:
    p = home().joinpath("state", *parts)
    p.mkdir(parents=True, exist_ok=True)
    return p


def load() -> dict:
    cfg = {"url": "http://localhost:8080", "token": None, "injectContext": False, "enforceReservations": False,
           "heartbeatSeconds": 30, "timeoutSeconds": 3}
    f = home() / "config.json"
    if f.exists():
        try:
            cfg.update(json.loads(f.read_text()))
        except Exception:
            pass
    if os.environ.get("ACC_URL"):
        cfg["url"] = os.environ["ACC_URL"]
    if os.environ.get("ACC_TOKEN"):
        cfg["token"] = os.environ["ACC_TOKEN"]
    cfg["url"] = cfg["url"].rstrip("/")
    return cfg


def save(updates: dict) -> Path:
    home().mkdir(parents=True, exist_ok=True)
    f = home() / "config.json"
    cur = {}
    if f.exists():
        try:
            cur = json.loads(f.read_text())
        except Exception:
            cur = {}
    cur.update({k: v for k, v in updates.items() if v is not None})
    tmp = f.with_suffix(".tmp")
    tmp.write_text(json.dumps(cur, indent=2))
    os.chmod(tmp, 0o600)
    tmp.replace(f)
    return f
