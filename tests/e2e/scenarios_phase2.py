"""Phase-2 E2E: attempts, verification gate, cost & budget enforcement, real stop propagation, resume, isolation.
Real processes: `acc run` wrapping a fake agent in a temporary git repo, `acc hook claude`, `acc verify`, `acc deps`, SIGKILL.
usage: python scenarios_phase2.py --operator-token-file .run/data/bootstrap-token --acc .venv/bin/acc --out tests/e2e/out"""
import argparse, json, os, random, shutil, signal, subprocess, sys, tempfile, threading, time, traceback, urllib.request, urllib.error

A = argparse.ArgumentParser()
A.add_argument("--url", default="http://localhost:8080")
A.add_argument("--operator-token-file", required=True)
A.add_argument("--acc", required=True)
A.add_argument("--out", required=True)
args = A.parse_args()
OP = open(args.operator_token_file).read().strip()
HERE = os.path.dirname(os.path.abspath(__file__))
WORK = tempfile.mkdtemp(prefix="acc-e2e2-")
KEY, KEY_B = "P2%04d" % random.randint(0, 9999), "Q2%04d" % random.randint(0, 9999)
MODEL = "e2e-model-" + KEY.lower()
results, ctx, procs = [], {}, []


class Err(Exception):
    def __init__(self, status, body):
        super().__init__("%s %s" % (status, body)); self.status, self.body = status, body
        self.code = (body or {}).get("error", {}).get("code")


def call(method, path, body=None, token=OP):
    req = urllib.request.Request(args.url + "/api/v1" + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json", "Authorization": "Bearer " + token})
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            raw = r.read(); return json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        try: b = json.loads(e.read())
        except Exception: b = None
        raise Err(e.code, b)


def tool(name, body, token): return call("POST", "/tools/" + name, body, token)


def expect_err(code, fn):
    try: fn()
    except Err as e:
        assert e.code == code, "expected %s got %s (%s)" % (code, e.code, e.body); return
    raise AssertionError("expected error " + code)


def check(c, msg):
    if not c: raise AssertionError(msg)


def wait_for(fn, timeout=30, every=0.3, msg="condition"):
    end = time.time() + timeout
    while time.time() < end:
        v = fn()
        if v: return v
        time.sleep(every)
    raise AssertionError("timeout waiting for " + msg)


def scenario(n, title):
    def deco(fn):
        def run():
            t0 = time.time()
            try:
                results.append({"n": n, "title": title, "status": "PASS", "evidence": fn() or "", "seconds": round(time.time() - t0, 1)})
            except Exception as e:
                results.append({"n": n, "title": title, "status": "FAIL", "evidence": "%s: %s" % (type(e).__name__, e),
                                "trace": traceback.format_exc()[-1500:], "seconds": round(time.time() - t0, 1)})
            r = results[-1]; print("[%s] %s %s (%ss)\n     %s" % (r["status"], n, title, r["seconds"], r["evidence"]), flush=True)
        return run
    return deco


def home(token, name, hb=1):
    h = os.path.join(WORK, "home-" + name); os.makedirs(h, exist_ok=True)
    json.dump({"url": args.url, "token": token, "heartbeatSeconds": hb, "stopGraceSeconds": 2}, open(os.path.join(h, "config.json"), "w"))
    return h


def env(h, **extra):
    e = dict(os.environ); e.update({"ACC_HOME": h, "ACC_URL": args.url, "E2E_MODEL": MODEL}); e.update(extra); return e


def git_repo(path):
    os.makedirs(path, exist_ok=True)
    for c in (["init", "-q", "-b", "main"], ["config", "user.email", "e2e@example.invalid"], ["config", "user.name", "e2e"]):
        subprocess.run(["git", "-C", path] + c, check=True)
    open(os.path.join(path, "requirements.txt"), "w").write("requests==2.32.3\n")
    subprocess.run(["git", "-C", path, "add", "-A"], check=True)
    subprocess.run(["git", "-C", path, "commit", "-qm", "init"], check=True)
    return subprocess.run(["git", "-C", path, "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()


# ------------------------------------------------------------------ fixtures
REPO = os.path.join(WORK, "repo"); BASE = git_repo(REPO)
P = call("POST", "/projects", {"key": KEY, "name": "Phase2 " + KEY, "repoPath": REPO})
PB = call("POST", "/projects", {"key": KEY_B, "name": "Other customer " + KEY_B})
call("POST", "/prices", {"model": MODEL, "currency": "USD", "inputPerMtok": "10", "outputPerMtok": "0", "version": "e2e-v1", "effectiveFrom": "2020-01-01T00:00:00Z", "source": "e2e"})
issue = lambda **b: call("POST", "/tokens", b)
T_AGENT = issue(kind="AGENT", name="p2-agent-" + KEY, role="AGENT", projectId=P["id"])["token"]          # project-scoped agent
T_AGENT2 = issue(kind="AGENT", name="p2-agent2-" + KEY, role="AGENT", projectId=P["id"])["token"]
REV = issue(kind="HUMAN", name="reviewer-" + KEY, role="REVIEWER")
T_REV = REV["token"]
call("POST", "/projects/%s/members" % KEY, {"principalId": REV["principalId"], "role": "REVIEWER"})
T_B = issue(kind="AGENT", name="b-agent-" + KEY_B, role="AGENT", projectId=PB["id"])["token"]
ME = call("GET", "/me")
H1, H2 = home(T_AGENT, "a1"), home(T_AGENT2, "a2")
T_CI = issue(kind="COLLECTOR", name="p2-ci-" + KEY, role="AGENT", projectId=P["id"])["token"]   # independent verifier
H_CI = home(T_CI, "ci")


def task(title, **kw):
    b = {"projectId": P["id"], "title": title, "status": "READY"}; b.update(kw); return call("POST", "/tasks", b)


def wrapped(h, task_key, mode, name):
    p = subprocess.Popen([args.acc, "run", "--provider", "codex", "--project", KEY, "--task", task_key, "--name", name, "--model", MODEL, "--",
                          sys.executable, os.path.join(HERE, "fake_agent.py"), args.acc, mode], env=env(h), cwd=REPO,
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    procs.append(p); return p


@scenario("P1", "작업 생성 → AI 세션 → 비용 귀속 → 변경·검증 → 검토 → 완료")
def p1():
    t = task("Add feature()", type="FEATURE", checklist=["implement"], ownerId=ME["id"], reviewerId=REV["principalId"], risk="LOW",
             acceptanceCriteria="feature() returns 42 and tests pass")
    ctx["t1"] = t
    p = wrapped(H1, t["key"], "work", "codex-" + KEY)
    out = p.communicate(timeout=90)[0]
    check(p.returncode == 0, "wrapper exit %s: %s" % (p.returncode, out[-500:]))
    d = call("GET", "/tasks/" + t["id"])
    check(d["status"] == "VERIFYING", "AI 'done' must not complete: status=%s" % d["status"])
    run = d["runs"][0]
    check(run["status"] == "COMPLETED" and run["baseCommit"] == BASE and run["headCommit"] and run["headCommit"] != BASE, "commits captured: %s" % run)
    check(run["controlLevel"] == "CONTROLLED", "wrapper run is enforceable")
    cost = [c for c in d["costs"] if c["costStatus"] == "PROVISIONAL"]
    check(cost and abs(float(cost[0]["amount"]) - 2.0) < 1e-6 and cost[0]["currency"] == "USD", "cost $2 attributed: %s" % d["costs"])
    check(any(v["provenance"] == "REPORTED" and v["kind"] == "TEST" for v in d["verifications"]), "self-reported test kept as REPORTED")
    src = call("GET", "/tasks/%s/provenance" % t["id"])["sources"][0]
    check(src["verification"] == "AI_STATEMENT", "agent cannot self-verify a source")
    dp = subprocess.run([args.acc, "deps", "--task", t["key"]], env=env(H1), cwd=REPO, capture_output=True, text=True, timeout=30)
    check(dp.returncode == 0, dp.stderr)
    deps = call("GET", "/tasks/%s/provenance" % t["id"])["dependencies"]
    check(any(x["name"] == "left-pad-e2e" and x["change"] == "ADDED" and x["licenseSource"] == "UNKNOWN" for x in deps), "dependency observed: %s" % deps)
    vr = subprocess.run([args.acc, "verify", "--task", t["key"], "--", sys.executable, "-c", "import feature; assert feature.feature() == 42"],
                        env=env(H_CI), cwd=REPO, capture_output=True, text=True, timeout=60)
    check(vr.returncode == 0, vr.stderr)
    d = call("GET", "/tasks/" + t["id"])
    check(d["status"] == "REVIEW", "observed test -> REVIEW, got %s" % d["status"])
    expect_err("REVIEW_REQUIRES_HUMAN", lambda: tool("complete_task", {"taskId": t["key"], "leaseToken": "x"}, T_AGENT))
    call("POST", "/verifications", {"taskId": t["id"], "kind": "REVIEW", "status": "PASSED", "summary": "reviewed diff"}, T_REV)
    d = call("GET", "/tasks/" + t["id"])
    check(d["status"] == "DONE", "reviewer accepted -> DONE")
    aud = call("GET", "/audit?taskId=" + t["key"])
    check(any(a["action"] == "review.passed" and a["role"] == "REVIEWER" for a in aud), "review audited with role")
    return "wrapper run COMPLETED %s→%s, $2.00 provisional (price e2e-v1), VERIFYING → acc deps (left-pad-e2e, license UNKNOWN) → acc verify by independent CI token (OBSERVED) → REVIEW → reviewer → DONE" % (BASE[:7], run["headCommit"][:7])


@scenario("P2", "하드 예산 초과 → 실행 프로세스 실제 중단 → 신규 시도 차단")
def p2():
    call("POST", "/policies", {"scope": "PROJECT", "projectId": KEY, "note": "e2e budget",
                               "body": {"budget": {"amount": 5, "currency": "USD", "warnPct": 50, "hard": True},
                                        "limits": {"runReserve": {"amount": 0.5, "currency": "USD"}}}})
    t = task("Expensive refactor", type="CHORE")
    p = wrapped(H1, t["key"], "spend", "codex-spender-" + KEY)
    child_seen = wait_for(lambda: (call("GET", "/tasks/" + t["id"]).get("activeRun") or {}).get("id"), msg="run started")
    p.communicate(timeout=60)                      # returns only if the wrapper really terminated the child
    d = call("GET", "/tasks/" + t["id"])
    run = d["runs"][0]
    check(run["status"] == "CANCELLED" and "BUDGET" in (run["cancelReason"] or "") and run["cancelAcknowledgedAt"], "run stopped: %s" % run)
    check(d["status"] == "BLOCKED" and "STOPPED" in (d["blocker"] or ""), "task blocked for a human decision: %s/%s" % (d["status"], d["blocker"]))
    spent = call("GET", "/projects/%s/budget" % KEY)
    overshoot = float(spent["spent"]) - 5
    t2 = task("Another one", type="CHORE")
    expect_err("BUDGET_EXCEEDED", lambda: tool("claim_task", {"taskId": t2["key"], "agentId": run["agentId"]}, T_AGENT))
    ctx["overshoot"] = overshoot
    return "spent %s USD of 5 (overshoot %.2f from in-flight usage before the next heartbeat), wrapper exit %s, run CANCELLED (%s), task BLOCKED, new claim → BUDGET_EXCEEDED" % (
        spent["spent"], overshoot, p.returncode, run["cancelAckSource"])


@scenario("P3", "Claude Code hook: 중단 신호(continue:false)와 명령 정책(deny/ask)")
def p3():
    call("POST", "/policies", {"scope": "PROJECT", "projectId": KEY, "note": "lift budget", "body": {"budget": None}})
    hh = home(T_AGENT2, "claude")
    ev = lambda name, **x: dict({"session_id": "cc-" + KEY, "transcript_path": "", "cwd": REPO, "hook_event_name": name}, **x)
    hook = lambda e: subprocess.run([args.acc, "hook", "claude"], input=json.dumps(e), text=True, capture_output=True, env=env(hh), timeout=20).stdout
    hook(ev("SessionStart", source="startup", model=MODEL))
    s = wait_for(lambda: next((x for x in call("GET", "/sessions?limit=300") if x["providerSessionId"] == "cc-" + KEY), None), msg="claude session")
    t = task("Docs update", type="DOCS")
    c = tool("claim_task", {"taskId": t["key"], "agentId": s["agentId"], "sessionId": s["id"]}, T_AGENT2)
    check(c["controlLevel"] == "CONTROLLED", "Claude hook session is enforceable")
    deny = json.loads(hook(ev("PreToolUse", tool_name="Bash", tool_input={"command": "rm -rf / --no-preserve-root"}, tool_use_id="b1")) or "{}")
    ask = json.loads(hook(ev("PreToolUse", tool_name="Bash", tool_input={"command": "git push --force origin main"}, tool_use_id="b2")) or "{}")
    ok = hook(ev("PreToolUse", tool_name="Bash", tool_input={"command": "ls -la"}, tool_use_id="b3"))
    check(deny["hookSpecificOutput"]["permissionDecision"] == "deny" and ask["hookSpecificOutput"]["permissionDecision"] == "ask" and not ok.strip(), "rules: %s %s %r" % (deny, ask, ok))
    check(len(call("GET", "/events?type=policy.decision&sessionId=" + s["id"])) == 2, "policy decisions recorded")
    call("POST", "/tasks/%s/stop" % t["id"], {"reason": "operator needs to rethink"})
    stop = json.loads(hook(ev("PreToolUse", tool_name="Edit", tool_input={"file_path": "x"}, tool_use_id="e1")) or "{}")
    check(stop.get("continue") is False and "rethink" in stop.get("stopReason", ""), "hook stopped Claude: %s" % stop)
    run = call("GET", "/tasks/" + t["id"])["runs"][0]
    check(run["status"] == "CANCELLED" and run["cancelAckSource"] == "CLAUDE_HOOK", "stop acknowledged by hook: %s" % run)
    return "rm -rf / → deny, force push → ask, ls → allowed; stop → PreToolUse returned continue:false; attempt CANCELLED (ack CLAUDE_HOOK)"


@scenario("P4", "장애(SIGKILL) 후 상태 확인 → 다른 AI가 재개 요약으로 이어받음")
def p4():
    t = task("Long migration", type="CHORE", checklist=["phase 1", "phase 2"], acceptanceCriteria="both phases applied")
    call("POST", "/decisions", {"projectId": P["id"], "taskId": t["id"], "title": "Use online migration", "decision": "no table locks"})
    p = wrapped(H1, t["key"], "hang", "codex-crash-" + KEY)
    wait_for(lambda: (call("GET", "/tasks/" + t["id"]).get("activeRun") or {}).get("id"), msg="run started")
    states = [os.path.join(H1, "state", "sessions", f) for f in os.listdir(os.path.join(H1, "state", "sessions"))]
    child = next(json.load(open(f))["pid"] for f in states if "codex" in f and json.load(open(f)).get("pid"))
    os.kill(p.pid, signal.SIGKILL); os.kill(child, signal.SIGKILL); p.wait()
    subprocess.run([args.acc, "collect", "--once"], env=env(H1), capture_output=True, timeout=30)
    d = call("GET", "/tasks/" + t["id"])
    check(d["runs"][0]["status"] == "ABANDONED" and "PROCESS_EXITED" in d["runs"][0]["endReason"], "crash observed: %s" % d["runs"][0])
    check(d["orphaned"] is True and d["status"] == "RUNNING", "task not failed, shown orphaned")
    a2 = tool("register_session", {"provider": "gemini-cli", "name": "gemini-" + KEY, "projectKey": KEY, "providerSessionId": "g-" + KEY, "integrationLevel": "WRAPPER"}, T_AGENT2)
    c = tool("claim_task", {"taskId": t["key"], "agentId": a2["agentId"], "sessionId": a2["sessionId"]}, T_AGENT2)
    rc = c["resumeContext"]
    check(c["attempt"] == 2 and rc["acceptanceCriteria"] == "both phases applied" and "phase 2" in rc["remaining"], "resume context")
    check(any("online migration" in x["title"].lower() for x in rc["decisions"]) and rc["permissions"]["commandRules"], "decisions + permissions carried")
    check(rc["attempts"][0]["status"] == "ABANDONED", "previous attempt visible")
    return "attempt 1 ABANDONED (PROCESS_EXITED, observed), task orphaned not failed; attempt 2 by gemini got resume context (criteria, remaining, decision, command rules)"


@scenario("P5", "프로젝트 격리: 다른 고객 프로젝트 토큰은 API·SSE로 접근 불가")
def p5():
    t1 = ctx["t1"]
    for path in ["/tasks/" + t1["key"], "/tasks/%s/resume-context" % t1["key"], "/tasks/%s/provenance" % t1["key"], "/projects/" + KEY, "/projects/%s/budget" % KEY]:
        expect_err("PROJECT_FORBIDDEN", lambda p=path: call("GET", p, token=T_B))
    for path in ["/tasks", "/overview", "/search?q=" + KEY, "/verifications/recent", "/usage", "/agents", "/sessions"]:
        body = json.dumps(call("GET", path, token=T_B))
        check(KEY not in body and "Phase2" not in body, "leak via " + path)
    got = {"a": [], "b": []}
    def listen(tok, bucket):
        try:
            with urllib.request.urlopen(args.url + "/api/v1/stream?access_token=" + tok, timeout=6) as r:
                for line in r:
                    if line.startswith(b"data:") and b"seq" in line: bucket.append(json.loads(line[5:]))
        except Exception:
            pass
    th = [threading.Thread(target=listen, args=(T_B, got["b"]), daemon=True), threading.Thread(target=listen, args=(T_AGENT, got["a"]), daemon=True)]
    [x.start() for x in th]; time.sleep(1)
    task("isolation probe event")
    time.sleep(2.5)
    check(any(m.get("projectId") == P["id"] for m in got["a"]), "own project's SSE received")
    check(not any(m.get("projectId") == P["id"] for m in got["b"]), "other project's SSE must not receive")
    return "5 direct reads → PROJECT_FORBIDDEN, 7 list/search/aggregate endpoints show no data, SSE: scoped A got %d hint(s), B got 0 for A" % len(got["a"])


@scenario("P6", "중복·지연 이벤트가 비용·상태를 왜곡하지 않음")
def p6():
    t = ctx["t1"]
    before = call("GET", "/usage?projectId=" + KEY)["totals"]
    sess = call("GET", "/sessions?projectId=%s&limit=50" % KEY)[0]
    ev = {"schemaVersion": "1.0", "eventId": "evt-dup-" + KEY, "eventType": "token.usage", "sessionId": sess["id"], "timestamp": "2026-11-30T00:00:00Z",
          "payload": {"records": [{"model": MODEL, "inputTokens": 100000, "sourceRef": "dup-" + KEY}]}}
    r1 = call("POST", "/events", {"events": [ev]}, T_AGENT)["results"][0]["status"]
    r2 = call("POST", "/events", {"events": [ev, dict(ev, eventId="evt-dup2-" + KEY)]}, T_AGENT)["results"]
    after = call("GET", "/usage?projectId=" + KEY)["totals"]
    check(int(after["inputTokens"]) - int(before["inputTokens"]) == 100000, "counted exactly once")
    v = {"taskId": t["id"], "kind": "LINT", "status": "PASSED", "provenance": "OBSERVED", "source": "ci", "sourceRef": "lint-" + KEY}
    a, b = call("POST", "/verifications", v, T_AGENT), call("POST", "/verifications", v, T_AGENT)
    check(a["id"] == b["id"], "verification retry deduplicated")
    check(call("GET", "/tasks/" + t["id"])["status"] == "DONE", "late/duplicate events do not reopen a DONE task")
    return "event replay: %s then %s; tokens +100000 once; verification retry → same record; DONE task unchanged" % (r1, [x["status"] for x in r2])


def main():
    print("Phase-2 E2E: project %s (+%s), work dir %s\n" % (KEY, KEY_B, WORK))
    for fn in (p1, p2, p3, p4, p5, p6):
        fn()
    for p in procs:
        if p.poll() is None: p.kill()
    for proj in (KEY, KEY_B):
        for s in call("GET", "/sessions?active=true&limit=500&projectId=" + proj):
            try: tool("close_session", {"sessionId": s["id"], "reason": "E2E_CLEANUP"}, OP)
            except Exception: pass
        try:
            cur = call("GET", "/projects/" + proj); call("PATCH", "/projects/" + proj, {"version": cur["version"], "status": "ARCHIVED"})
        except Exception as e: print("archive failed", e)
    os.makedirs(args.out, exist_ok=True)
    json.dump({"project": KEY, "results": results}, open(os.path.join(args.out, "e2e-phase2.json"), "w"), indent=2, ensure_ascii=False)
    passed = sum(r["status"] == "PASS" for r in results)
    with open(os.path.join(args.out, "e2e-phase2.md"), "w") as f:
        f.write("# Phase-2 E2E results (%s)\n\nProject `%s` - %d/%d passed\n\n| # | Scenario | Result | Evidence |\n|---|---|---|---|\n" % (
            time.strftime("%Y-%m-%d %H:%M UTC", time.gmtime()), KEY, passed, len(results)))
        for r in results: f.write("| %s | %s | %s | %s |\n" % (r["n"], r["title"], r["status"], r["evidence"].replace("|", "/")))
    print("\n%d/%d phase-2 scenarios passed" % (passed, len(results)))
    shutil.rmtree(WORK, ignore_errors=True)
    sys.exit(0 if passed == len(results) else 1)


main()
