"""Exercise a real Codex child waiting for stdin. No prompt is submitted.

Pass the native binary path. --server additionally tests the full collector and
HTTP API on a disposable CI host with its own ACC_HOME and empty database.
"""
import argparse
import os
import subprocess
import tempfile
import time

import psutil
from acc import collector, discovery
from acc.client import Client


def collect(client):
    result = collector.sweep(client)
    print("collector:", result, flush=True)
    assert "error" not in result, result
    assert "discovered" in result, "installed package contains an obsolete collector"


def via_server(row):
    client = Client()
    collect(client)
    collect(client)
    sessions = client.get("/api/v1/sessions?active=true")
    matches = [s for s in sessions if s["providerSessionId"] == "local-" + row["identity"]]
    assert len(matches) == 1, "expected one real session after repeated discovery"
    session = matches[0]
    assert session["pid"] == row["pid"] and session["integrationLevel"] == "PROCESS"
    url = "/api/v1/sessions/" + session["id"]
    client.post(url + "/stop", {"processIdentity": session["processIdentity"]})
    assert client.get(url)["status"] != "ENDED"
    collect(client)
    return client, url


def main(executable, server):
    with tempfile.TemporaryDirectory() as directory:
        child = subprocess.Popen([executable, "exec", "--skip-git-repo-check", "-"],
                                 env={**os.environ, "CODEX_HOME": directory}, cwd=directory,
                                 stdin=subprocess.PIPE, stdout=subprocess.DEVNULL)
        try:
            proc = psutil.Process(child.pid)
            for _ in range(50):
                rows = discovery.scan([proc])
                if rows:
                    break
                time.sleep(.1)
            assert len(rows) == 1 and rows[0]["provider"] == "codex"
            assert not discovery.terminate({**rows[0], "identity": "0" * 64})
            assert child.poll() is None
            if server:
                client, url = via_server(rows[0])
            else:
                assert discovery.terminate(rows[0])
            child.wait(timeout=5)
            assert discovery.lifetime(child.pid) is None
            if server:
                collect(client)
                session = client.get(url)
                assert session["status"] == "ENDED" and session["endReason"] == "PROCESS_EXITED"
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=5)
            child.stdin.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("executable")
    parser.add_argument("--server", action="store_true")
    args = parser.parse_args()
    main(args.executable, args.server)
