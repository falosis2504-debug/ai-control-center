"""Verify discovery and termination against a real Codex CLI waiting for stdin.

Run with the agent installed. Requires the native Codex binary as argv[1].
Only the test's own child is eligible for a signal. No prompt is submitted.
"""
import os
import subprocess
import sys
import tempfile
import time

import psutil
from acc import discovery


def main(executable):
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
            assert discovery.terminate(rows[0])
            child.wait(timeout=5)
            assert discovery.lifetime(child.pid) is None
        finally:
            if child.poll() is None:
                child.terminate()
                child.wait(timeout=5)
            child.stdin.close()


if __name__ == "__main__":
    main(sys.argv[1])
