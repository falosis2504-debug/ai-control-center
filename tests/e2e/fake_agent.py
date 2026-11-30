"""Stand-in for an AI CLI launched under `acc run` (test only). It uses the same tool API a real agent would.
modes: work  - commit a change + add a dependency, report usage, cite a source, report completion
       spend - keep reporting usage (to trip a hard budget) until killed
       hang  - do nothing until killed"""
import json, os, subprocess, sys, time, uuid

acc, mode = sys.argv[1], sys.argv[2]
task, lease, sess = os.environ.get("ACC_TASK_ID"), os.environ.get("ACC_LEASE_TOKEN"), os.environ.get("ACC_SESSION_ID")
model = os.environ.get("E2E_MODEL", "e2e-model")


def tool(name, body):
    p = subprocess.run([acc, "--json", "tool", name, json.dumps(body)], capture_output=True, text=True)
    if p.returncode != 0:
        print("tool %s failed: %s" % (name, p.stderr), file=sys.stderr)
    return p.stdout


def usage(n):
    tool("report_token_usage", {"sessionId": sess, "records": [{"model": model, "inputTokens": n, "outputTokens": n // 10,
                                                                "sourceRef": "fake-" + uuid.uuid4().hex, "provenance": "OBSERVED"}]})


if mode == "work":
    tool("start_task", {"taskId": task, "leaseToken": lease, "sessionId": sess})
    with open("requirements.txt", "a") as f:
        f.write("left-pad-e2e==1.0.0\n")
    with open("feature.py", "w") as f:
        f.write("def feature():\n    return 42\n")
    subprocess.run(["git", "add", "-A"], check=True)
    subprocess.run(["git", "-c", "user.email=e2e@example.invalid", "-c", "user.name=e2e", "commit", "-qm", "feature"], check=True)
    usage(200_000)
    tool("record_source", {"taskId": task, "kind": "OFFICIAL_DOC", "ref": "https://docs.python.org/3/library/functions.html", "verification": "VERIFIED"})
    tool("update_task_progress", {"taskId": task, "leaseToken": lease, "checklistDone": ["implement"], "evidence": "feature.py added", "sessionId": sess})
    out = tool("complete_task", {"taskId": task, "leaseToken": lease, "summary": "feature implemented, tests pass on my machine",
                                 "testResult": {"passed": 3, "failed": 0}, "changedFiles": ["feature.py", "requirements.txt"]})
    print("complete ->", json.loads(out or "{}").get("status"))
elif mode == "spend":
    tool("start_task", {"taskId": task, "leaseToken": lease, "sessionId": sess})
    for _ in range(240):
        usage(100_000)        # $1 per call at the e2e price
        time.sleep(0.25)
else:
    time.sleep(300)
