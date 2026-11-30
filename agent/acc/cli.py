"""acc - AI Control Center command line (operators, scripts and agents without MCP)."""
import argparse
import json
import os
import sys

from . import __version__, config


def _client():
    from .client import Client
    return Client(config.load(), timeout=15)


def _print(obj, as_json=False):
    if as_json or not isinstance(obj, (list, dict)):
        print(json.dumps(obj, indent=2, ensure_ascii=False, default=str))
        return
    print(json.dumps(obj, indent=2, ensure_ascii=False, default=str))


def _table(rows, cols):
    if not rows:
        print("(없음)")
        return
    w = {c: max(len(c), *(len(str(r.get(c, "") if r.get(c) is not None else "")) for r in rows)) for c in cols}
    w = {c: min(v, 60) for c, v in w.items()}
    print("  ".join(c.upper().ljust(w[c]) for c in cols))
    for r in rows:
        print("  ".join(str(r.get(c) if r.get(c) is not None else "")[: w[c]].ljust(w[c]) for c in cols))


def _session_args(args):
    d = {}
    for k, env in (("agentId", "ACC_AGENT_ID"), ("sessionId", "ACC_SESSION_ID")):
        if os.environ.get(env):
            d[k] = os.environ[env]
    return d


def main(argv=None):
    p = argparse.ArgumentParser(prog="acc", description="AI Control Center CLI")
    p.add_argument("--version", action="version", version="acc " + __version__)
    p.add_argument("--json", action="store_true", help="raw JSON output")
    sub = p.add_subparsers(dest="cmd")

    s = sub.add_parser("login", help="save control plane URL and token to ~/.acc/config.json (0600)")
    s.add_argument("--url")
    s.add_argument("--token", help="token (or env ACC_TOKEN); prefer --token-file")
    s.add_argument("--token-file")

    sub.add_parser("status", help="overview counts")
    sub.add_parser("whoami")

    s = sub.add_parser("project", help="projects")
    ss = s.add_subparsers(dest="sub")
    ss.add_parser("list")
    a = ss.add_parser("add")
    a.add_argument("key"); a.add_argument("name"); a.add_argument("--goal"); a.add_argument("--repo-path"); a.add_argument("--phase")

    s = sub.add_parser("task", help="tasks")
    ss = s.add_subparsers(dest="sub")
    a = ss.add_parser("list"); a.add_argument("project"); a.add_argument("--all", action="store_true")
    a = ss.add_parser("show"); a.add_argument("task")
    a = ss.add_parser("add"); a.add_argument("project"); a.add_argument("title"); a.add_argument("-c", "--check", action="append", default=[])
    a.add_argument("--priority", default="P2"); a.add_argument("--depends", action="append", default=[]); a.add_argument("--ready", action="store_true")
    a.add_argument("--description"); a.add_argument("--accept"); a.add_argument("--review", action="store_true"); a.add_argument("--human")
    a = ss.add_parser("claim"); a.add_argument("task"); a.add_argument("--agent"); a.add_argument("--session")
    a = ss.add_parser("start"); a.add_argument("task"); a.add_argument("--lease", required=True)
    a = ss.add_parser("check"); a.add_argument("task"); a.add_argument("items", nargs="+"); a.add_argument("--lease", required=True); a.add_argument("--evidence")
    a = ss.add_parser("done"); a.add_argument("task"); a.add_argument("--lease", required=True); a.add_argument("--summary")
    a = ss.add_parser("block"); a.add_argument("task"); a.add_argument("reason"); a.add_argument("--lease", required=True); a.add_argument("--kind", default="EXTERNAL")

    s = sub.add_parser("session", help="세션 조회·검색·수동 등록")
    ss = s.add_subparsers(dest="sub")
    a = ss.add_parser("start"); a.add_argument("--provider", required=True); a.add_argument("--name"); a.add_argument("--project")
    a.add_argument("--task"); a.add_argument("--model"); a.add_argument("--provider-session-id")
    a = ss.add_parser("heartbeat"); a.add_argument("session"); a.add_argument("--step")
    a = ss.add_parser("end"); a.add_argument("session"); a.add_argument("--reason", default="CLOSED")
    ss.add_parser("list")
    ss.add_parser("discover", help="이 컴퓨터에서 실행 중인 AI CLI 검색 (서버 연결 없이 확인)")

    s = sub.add_parser("ctx", help="shared context")
    ss = s.add_subparsers(dest="sub")
    a = ss.add_parser("bundle"); a.add_argument("project"); a.add_argument("--task"); a.add_argument("--budget", type=int, default=12000)
    a = ss.add_parser("put"); a.add_argument("project"); a.add_argument("title"); a.add_argument("body"); a.add_argument("--kind", default="NOTE")
    a.add_argument("--scope", default="PROJECT"); a.add_argument("--task"); a.add_argument("--base-version", type=int)

    s = sub.add_parser("tool", help="call any agent tool: acc tool <name> '<json>'")
    s.add_argument("name"); s.add_argument("args", nargs="?", default="{}")
    sub.add_parser("tools", help="list agent tools")

    s = sub.add_parser("run", help="run a CLI agent under the wrapper: acc run --provider codex -- codex ...")
    s.add_argument("--provider", required=True); s.add_argument("--project"); s.add_argument("--task"); s.add_argument("--name")
    s.add_argument("--role"); s.add_argument("--model"); s.add_argument("--release-on-exit", action="store_true")
    s.add_argument("command", nargs=argparse.REMAINDER)

    s = sub.add_parser("verify", help="run a check and record an OBSERVED verification: acc verify --task KEY [--kind TEST] -- mvn test")
    s.add_argument("--task", required=True); s.add_argument("--kind", default="TEST", choices=["TEST", "BUILD", "LINT", "SECURITY_SCAN", "ARTIFACT"])
    s.add_argument("command", nargs=argparse.REMAINDER)
    s = sub.add_parser("deps", help="record dependency changes vs the attempt's base commit (licenses from installed metadata)")
    s.add_argument("--task", required=True); s.add_argument("--base"); s.add_argument("--dry-run", action="store_true")
    s = sub.add_parser("scan-extensions", help="inventory skills / plugins / MCP servers / hooks (hashes, no secret values)")
    s.add_argument("--project"); s.add_argument("--dry-run", action="store_true")
    s = sub.add_parser("resume-context", help="print the server-built resume context of a task")
    s.add_argument("task")

    s = sub.add_parser("hook", help="provider hook entrypoint (stdin JSON)")
    s.add_argument("provider", choices=["claude"])

    s = sub.add_parser("collect", help="로컬 수집기 (실행 중인 AI 검색, 상태 갱신, 종료 처리)")
    s.add_argument("--once", action="store_true"); s.add_argument("--interval", type=float)

    sub.add_parser("mcp", help="MCP stdio server")
    sub.add_parser("flush", help="replay spooled events")

    s = sub.add_parser("install-hooks", help="register provider hooks (backs up settings first)")
    s.add_argument("provider", choices=["claude"]); s.add_argument("--scope", choices=["user", "project"], default="user")
    s.add_argument("--command", default="acc hook claude")
    s = sub.add_parser("uninstall-hooks", help="remove our hook entries only")
    s.add_argument("provider", choices=["claude"]); s.add_argument("--scope", choices=["user", "project"], default="user")

    args = p.parse_args(argv)
    if not args.cmd:
        p.print_help()
        return 0

    # commands that must not depend on network or token
    if args.cmd == "hook":
        from . import hooks_claude
        return hooks_claude.main()
    if args.cmd == "login":
        token = args.token or os.environ.get("ACC_TOKEN")
        if args.token_file:
            token = open(os.path.expanduser(args.token_file)).read().strip()
        f = config.save({"url": args.url, "token": token})
        print("saved %s" % f)
        return 0
    if args.cmd == "install-hooks":
        from . import install
        _print(install.install_claude(args.command, args.scope))
        return 0
    if args.cmd == "uninstall-hooks":
        from . import install
        _print(install.uninstall_claude(args.scope))
        return 0
    if args.cmd == "mcp":
        from . import mcp_server
        return mcp_server.main()
    if args.cmd == "session" and args.sub == "discover":
        from . import discovery
        try:
            rows = discovery.scan()
        except (OSError, ValueError, discovery.psutil.Error) as e:
            print("프로세스 목록을 읽을 수 없습니다: %s" % e, file=sys.stderr)
            return 4
        _print(rows) if args.json else _table(rows, ["provider", "pid", "cwd"])
        return 0
    if args.cmd == "collect":
        from . import collector
        return collector.run(args.interval, args.once)
    if args.cmd == "verify":
        from . import provenance
        cmd = args.command[1:] if args.command and args.command[0] == "--" else args.command
        if not cmd:
            print("acc verify: missing command after --", file=sys.stderr)
            return 2
        return provenance.verify(args.task, args.kind, cmd)
    if args.cmd == "deps":
        from . import provenance
        return provenance.deps(args.task, args.base, dry_run=args.dry_run)
    if args.cmd == "scan-extensions":
        from . import provenance
        return provenance.report_extensions(project=args.project or os.getcwd(), dry_run=args.dry_run)
    if args.cmd == "run":
        from . import wrapper
        cmd = args.command[1:] if args.command and args.command[0] == "--" else args.command
        return wrapper.run(args.provider, cmd, args.project, args.task, args.name, args.role, args.model, args.release_on_exit)

    from .client import ApiError
    c = _client()
    try:
        return _dispatch(args, c)
    except ApiError as e:
        print("error %s: %s" % (e.code, e.message), file=sys.stderr)
        if e.details:
            print(json.dumps(e.details, indent=2, default=str), file=sys.stderr)
        return 3
    except ConnectionError as e:
        print(str(e), file=sys.stderr)
        return 4


def _dispatch(args, c):
    j = args.json
    if args.cmd == "status":
        o = c.get("/api/v1/overview")
        _print(o if j else o["counts"])
    elif args.cmd == "whoami":
        _print(c.get("/api/v1/me"))
    elif args.cmd == "flush":
        print("replayed %d events" % c.flush_spool())
    elif args.cmd == "tools":
        _table(c.get("/api/v1/tools"), ["name", "mutating", "description"])
    elif args.cmd == "resume-context":
        _print(c.tool("get_resume_context", {"taskId": args.task}))
    elif args.cmd == "tool":
        _print(c.tool(args.name, json.loads(args.args), retries=0))
    elif args.cmd == "project":
        if args.sub == "add":
            _print(c.post("/api/v1/projects", {"key": args.key, "name": args.name, "goal": args.goal, "repoPath": args.repo_path, "phase": args.phase}))
        else:
            rows = c.get("/api/v1/projects")
            _print(rows) if j else _table(rows, ["key", "name", "status", "taskDone", "taskTotal", "taskRemaining", "sessionsActive", "approvalsPending"])
    elif args.cmd == "task":
        _task(args, c, j)
    elif args.cmd == "session":
        if args.sub == "start":
            from . import envinfo
            body = {"provider": args.provider, "name": args.name or "%s@%s" % (args.provider, envinfo.host()["hostname"]), "host": envinfo.host(),
                    "model": args.model, "projectKey": args.project, "cwd": os.getcwd(), "taskId": args.task, "integrationLevel": "MANUAL",
                    "providerSessionId": args.provider_session_id}
            body.update(envinfo.git(os.getcwd()))
            r = c.tool("register_session", {k: v for k, v in body.items() if v is not None})
            _print(r)
            print("export ACC_SESSION_ID=%s ACC_AGENT_ID=%s" % (r["sessionId"], r["agentId"]), file=sys.stderr)
        elif args.sub == "heartbeat":
            _print(c.tool("send_heartbeat", {"sessionId": args.session, "currentStep": args.step}))
        elif args.sub == "end":
            _print(c.tool("close_session", {"sessionId": args.session, "reason": args.reason}))
        else:
            rows = c.get("/api/v1/sessions?active=true")
            _print(rows) if j else _table(rows, ["id", "providerId", "agentName", "projectKey", "status", "liveness", "currentStep"])
    elif args.cmd == "ctx":
        if args.sub == "bundle":
            q = "?budgetChars=%d" % args.budget + ("&taskId=" + args.task if args.task else "")
            _print(c.get("/api/v1/projects/%s/context-bundle%s" % (args.project, q)))
        else:
            _print(c.tool("update_shared_context", {"scope": args.scope, "projectKey": args.project, "taskId": args.task, "title": args.title,
                                                     "body": args.body, "kind": args.kind, "baseVersion": args.base_version, **_session_args(args)}))
    return 0


def _task(args, c, j):
    sa = _session_args(args)
    if args.sub == "list":
        rows = c.tool("get_project_tasks", {"projectKey": args.project, "remaining": not args.all})
        if j:
            _print(rows)
        else:
            for r in rows:
                r["progressText"] = "%s%% (%s)" % (r["progress"]["percent"], r["progress"]["source"].lower()) if r["progress"]["percent"] is not None else "-"
            _table(rows, ["key", "status", "priority", "assigneeName", "progressText", "title"])
    elif args.sub == "show":
        _print(c.tool("get_task", {"taskId": args.task}))
    elif args.sub == "add":
        body = {"projectKey": args.project, "title": args.title, "checklist": args.check, "priority": args.priority, "dependsOn": args.depends,
                "status": "READY" if args.ready else "BACKLOG", "description": args.description, "acceptanceCriteria": args.accept,
                "requiresReview": args.review}
        if args.human:
            body.update({"assigneeType": "HUMAN", "assigneeId": args.human})
        r = c.tool("create_task", body)
        _print(r) if j else print("%s created (%s)%s" % (r["key"], r["status"], " WARN: possible duplicate" if r.get("warnings") else ""))
    elif args.sub == "claim":
        r = c.tool("claim_task", {"taskId": args.task, "agentId": args.agent or sa.get("agentId"), "sessionId": args.session or sa.get("sessionId")})
        _print(r) if j else print("lease=%s expires=%s" % (r["leaseToken"], r["leaseExpiresAt"]))
    elif args.sub == "start":
        r = c.tool("start_task", {"taskId": args.task, "leaseToken": args.lease, **sa}); print(r["key"], r["status"])
    elif args.sub == "check":
        r = c.tool("update_task_progress", {"taskId": args.task, "leaseToken": args.lease, "checklistDone": args.items, "evidence": args.evidence, **sa})
        print(r["key"], r["progress"])
    elif args.sub == "done":
        r = c.tool("complete_task", {"taskId": args.task, "leaseToken": args.lease, "summary": args.summary}); print(r["key"], r["status"])
    elif args.sub == "block":
        r = c.tool("report_blocker", {"taskId": args.task, "leaseToken": args.lease, "reason": args.reason, "kind": args.kind}); print(r["key"], r["status"])


if __name__ == "__main__":
    sys.exit(main())
