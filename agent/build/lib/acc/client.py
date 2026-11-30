"""HTTP client for the control plane. Events that cannot be delivered are spooled to disk and replayed later;
replays are safe because the server deduplicates on eventId."""
import json
import os
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone

from . import config


class ApiError(Exception):
    def __init__(self, status, code, message, details=None):
        super().__init__(f"{code}: {message}")
        self.status, self.code, self.message, self.details = status, code, message, details or {}


def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def new_event_id() -> str:
    return "evt_" + uuid.uuid4().hex


class Client:
    def __init__(self, cfg=None, timeout=None):
        self.cfg = cfg or config.load()
        self.timeout = timeout or float(self.cfg.get("timeoutSeconds", 3))

    def _req(self, method, path, body=None, retries=0):
        data = None if body is None else json.dumps(body).encode()
        headers = {"Content-Type": "application/json", "User-Agent": "acc-agent"}
        if self.cfg.get("token"):
            headers["Authorization"] = "Bearer " + self.cfg["token"]
        last = None
        for attempt in range(retries + 1):
            req = urllib.request.Request(self.cfg["url"] + path, data=data, method=method, headers=headers)
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as r:
                    raw = r.read()
                    return json.loads(raw) if raw else None
            except urllib.error.HTTPError as e:
                try:
                    err = json.loads(e.read()).get("error", {})
                except Exception:
                    err = {}
                raise ApiError(e.code, err.get("code", "HTTP_%d" % e.code), err.get("message", str(e)), err.get("details"))
            except (urllib.error.URLError, OSError, TimeoutError) as e:
                last = e
                if attempt < retries:
                    time.sleep(min(2 ** attempt * 0.5, 4))
        raise ConnectionError("control plane unreachable at %s: %s" % (self.cfg["url"], last))

    def get(self, path):
        return self._req("GET", path)

    def post(self, path, body=None):
        return self._req("POST", path, body or {})

    def tool(self, name, args=None, retries=1):
        return self._req("POST", "/api/v1/tools/" + name, args or {}, retries=retries)

    # ---------------------------------------------------------------- events + spool
    def envelope(self, event_type, payload=None, **ids):
        e = {"schemaVersion": "1.0", "eventId": new_event_id(), "eventType": event_type, "timestamp": now_iso(),
             "source": ids.pop("source", "acc-agent"), "provenance": ids.pop("provenance", "OBSERVED"),
             "payload": payload or {}}
        e.update({k: v for k, v in ids.items() if v is not None})
        return e

    def send_events(self, events, spool_on_failure=True):
        """Returns per-event results, or None if spooled."""
        try:
            self.flush_spool()
            return self.post("/api/v1/events", {"events": events})["results"]
        except ConnectionError:
            if spool_on_failure:
                spool(events)
            return None

    def flush_spool(self):
        d = config.state_dir("spool")
        files = sorted(d.glob("*.jsonl"))
        sent = 0
        for f in files:
            events = [json.loads(line) for line in f.read_text().splitlines() if line.strip()]
            if events:
                self.post("/api/v1/events", {"events": events})   # raises ConnectionError -> stop, keep file
            f.unlink()
            sent += len(events)
        return sent


def spool(events):
    d = config.state_dir("spool")
    f = d / ("%d-%d.jsonl" % (time.time() * 1000, os.getpid()))
    with open(f, "a") as fh:
        for e in events:
            fh.write(json.dumps(e) + "\n")
