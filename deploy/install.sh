#!/usr/bin/env bash
# AI Control Center - one-click agent installer (Linux / macOS).
#
# Connects this machine to a control plane: installs the `acc` agent into ~/.acc/venv, writes ~/.acc/config.json
# (0600), optionally registers Claude Code hooks + MCP server and a background collector, then runs a connectivity
# check. Every change is recorded in ~/.acc/install-manifest.json and existing files are backed up first, so
# `install.sh --uninstall` restores the previous state.
#
#   ./deploy/install.sh --url http://ctrl.internal:8080 --token-file ~/acc-token [--claude-hooks yes|no|ask] [--mcp yes|no|ask]
#                       [--collector yes|no] [--source <repo>/agent] [--yes]
#   ./deploy/install.sh --uninstall [--purge]
set -euo pipefail

URL="http://localhost:8080"; TOKEN_FILE=""; CLAUDE_HOOKS="ask"; MCP="ask"; COLLECTOR="no"; UNINSTALL=0; PURGE=0; YES=0
SRC="$(cd "$(dirname "$0")/.." && pwd)/agent"
ACC_HOME="${ACC_HOME:-$HOME/.acc}"
MANIFEST="$ACC_HOME/install-manifest.json"
REPORT="$ACC_HOME/install-report.txt"

while [ $# -gt 0 ]; do
  case "$1" in
    --url) URL="$2"; shift 2;;
    --token-file) TOKEN_FILE="$2"; shift 2;;
    --claude-hooks) CLAUDE_HOOKS="$2"; shift 2;;
    --mcp) MCP="$2"; shift 2;;
    --collector) COLLECTOR="$2"; shift 2;;
    --source) SRC="$2"; shift 2;;
    --uninstall) UNINSTALL=1; shift;;
    --purge) PURGE=1; shift;;
    --yes|-y) YES=1; shift;;
    -h|--help) sed -n '2,14p' "$0"; exit 0;;
    *) echo "unknown option: $1" >&2; exit 2;;
  esac
done

say()  { printf '\033[1m==>\033[0m %s\n' "$*"; echo "$*" >> "$REPORT" 2>/dev/null || true; }
warn() { printf '\033[33m[warn]\033[0m %s\n' "$*"; echo "WARN $*" >> "$REPORT" 2>/dev/null || true; }
die()  { printf '\033[31m[error]\033[0m %s\n' "$*" >&2; echo "ERROR $*" >> "$REPORT" 2>/dev/null || true; exit 1; }
ask()  { # ask "question" default(yes|no) -> 0 yes / 1 no
  local q="$1" def="$2" ans
  if [ "$YES" = 1 ]; then [ "$def" = yes ]; return; fi
  if [ ! -t 0 ]; then [ "$def" = yes ]; return; fi
  read -r -p "$q [$( [ "$def" = yes ] && echo Y/n || echo y/N )] " ans || true
  ans="${ans:-$def}"; case "$ans" in y|Y|yes) return 0;; *) return 1;; esac
}
record() { # record <type> <json-fields>   append a change to the manifest
  python3 - "$MANIFEST" "$1" "$2" <<'PY'
import json, sys, os, time
p, kind, fields = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])
m = json.load(open(p)) if os.path.exists(p) else {"changes": []}
m["changes"].append({"type": kind, "at": time.strftime("%Y-%m-%dT%H:%M:%S"), **fields})
json.dump(m, open(p, "w"), indent=2)
PY
}

# ------------------------------------------------------------------ uninstall / rollback
if [ "$UNINSTALL" = 1 ]; then
  [ -f "$MANIFEST" ] || die "no install manifest at $MANIFEST"
  ACC="$ACC_HOME/bin/acc"
  python3 - "$MANIFEST" <<'PY' | while IFS=$'\t' read -r kind a b; do
import json, sys
for c in reversed(json.load(open(sys.argv[1]))["changes"]):
    print("\t".join([c["type"], c.get("path", c.get("name", "")), c.get("backup") or c.get("scope", "") or "-"]))
PY
    case "$kind" in
      claude_hooks)  if [ -x "$ACC" ]; then "$ACC" uninstall-hooks claude --scope user >/dev/null && say "removed Claude Code hooks (only acc entries)"; fi;;
      claude_mcp)    if command -v claude >/dev/null; then claude mcp remove "$a" --scope user >/dev/null 2>&1 && say "removed MCP server '$a'" || warn "could not remove MCP '$a'"; fi;;
      systemd_unit)  systemctl --user disable --now acc-collector.service >/dev/null 2>&1 || true; rm -f "$a"; say "removed collector unit";;
      launchd_agent) launchctl unload "$a" >/dev/null 2>&1 || true; rm -f "$a"; say "removed collector agent";;
      config)        if [ "$b" != "-" ] && [ -f "$b" ]; then mv "$b" "$a"; say "restored previous $a"; else rm -f "$a"; say "removed $a"; fi;;
      venv)          rm -rf "$a" "$ACC_HOME/bin"; say "removed $a";;
    esac
  done
  rm -f "$MANIFEST"
  if [ "$PURGE" = 1 ]; then rm -rf "$ACC_HOME"; say "purged $ACC_HOME"; fi
  say "uninstall complete"
  exit 0
fi

# ------------------------------------------------------------------ install
mkdir -p "$ACC_HOME"; : > "$REPORT"; chmod 700 "$ACC_HOME"
OS="$(uname -s)"; ARCH="$(uname -m)"
say "AI Control Center agent installer - $OS/$ARCH"
case "$OS" in Linux|Darwin) ;; *) die "unsupported OS $OS (use deploy/install.ps1 on Windows)";; esac

command -v python3 >/dev/null || die "python3 >= 3.9 is required"
python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 9) else 1)' || die "python3 >= 3.9 is required"
python3 -c 'import venv' 2>/dev/null || die "python3 venv module missing (e.g. apt install python3-venv)"
[ -f "$SRC/pyproject.toml" ] || die "agent source not found at $SRC (use --source)"
for t in git tmux claude codex gemini; do
  if command -v "$t" >/dev/null; then say "found $t: $(command -v "$t")"; else say "not found: $t"; fi
done

# 1) agent package in an isolated venv
if [ ! -x "$ACC_HOME/venv/bin/python" ]; then
  python3 -m venv "$ACC_HOME/venv"; record venv "{\"path\": \"$ACC_HOME/venv\"}"
fi
"$ACC_HOME/venv/bin/pip" install -q --upgrade pip >/dev/null 2>&1 || true
if ! "$ACC_HOME/venv/bin/pip" install -q "$SRC[mcp]" 2>/dev/null; then
  warn "MCP extra could not be installed; installing core agent only (acc mcp will be unavailable)"
  "$ACC_HOME/venv/bin/pip" install -q "$SRC"
fi
mkdir -p "$ACC_HOME/bin"; ln -sf "$ACC_HOME/venv/bin/acc" "$ACC_HOME/bin/acc"
ACC="$ACC_HOME/bin/acc"
say "installed acc $("$ACC" --version | awk '{print $2}') -> $ACC"

# 2) config (back up any existing file; token never echoed)
CFG="$ACC_HOME/config.json"; BACKUP=""
if [ -f "$CFG" ]; then BACKUP="$CFG.bak-$(date +%Y%m%d%H%M%S)"; cp -p "$CFG" "$BACKUP"; say "backed up existing config to $BACKUP"; fi
TOKEN="${ACC_TOKEN:-}"
[ -n "$TOKEN_FILE" ] && TOKEN="$(tr -d '[:space:]' < "$TOKEN_FILE")"
if [ -z "$TOKEN" ] && [ -t 0 ] && [ "$YES" = 0 ]; then read -r -s -p "Agent token (input hidden): " TOKEN; echo; fi
[ -n "$TOKEN" ] || die "no token: pass --token-file or ACC_TOKEN (issue one in the UI: Settings > Tokens)"
ACC_HOME="$ACC_HOME" ACC_TOKEN="$TOKEN" "$ACC" login --url "$URL" >/dev/null
record config "{\"path\": \"$CFG\", \"backup\": \"$BACKUP\"}"
say "wrote $CFG (mode 600)"

# 3) connectivity check (fails loudly, nothing else is changed if the control plane is unreachable)
WHO="$(ACC_HOME="$ACC_HOME" "$ACC" --json whoami 2>&1)" || die "cannot reach control plane at $URL: $WHO"
say "connected to $URL as $(echo "$WHO" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["name"], "(" + d["role"] + ")")')"

# 4) Claude Code integration (native hooks + MCP), only with consent
if command -v claude >/dev/null; then
  if [ "$CLAUDE_HOOKS" = yes ] || { [ "$CLAUDE_HOOKS" = ask ] && ask "Register Claude Code hooks in ~/.claude/settings.json (backup is made)?" no; }; then
    OUT="$(ACC_HOME="$ACC_HOME" "$ACC" install-hooks claude --scope user --command "$ACC hook claude")"
    BK="$(echo "$OUT" | python3 -c 'import json,sys; print(json.load(sys.stdin)["backup"] or "")')"
    record claude_hooks "{\"path\": \"$HOME/.claude/settings.json\", \"backup\": \"$BK\"}"
    say "Claude Code hooks registered ($(echo "$OUT" | python3 -c 'import json,sys; print(len(json.load(sys.stdin)["added"]))') events)"
  fi
  if [ "$MCP" = yes ] || { [ "$MCP" = ask ] && ask "Register the acc MCP server for Claude Code (user scope)?" no; }; then
    if claude mcp add --scope user acc -- "$ACC" mcp >/dev/null 2>&1; then record claude_mcp '{"name": "acc", "scope": "user"}'; say "MCP server 'acc' registered"
    else warn "claude mcp add failed (already registered?)"; fi
  fi
else
  say "Claude Code not found: skip native hooks. Other CLIs: run them as  acc run --provider <codex|gemini-cli|generic> -- <command>"
fi

# 5) collector (heartbeats + crash detection) as a user service
if [ "$COLLECTOR" = yes ]; then
  if [ "$OS" = Linux ] && command -v systemctl >/dev/null && systemctl --user show-environment >/dev/null 2>&1; then
    U="$HOME/.config/systemd/user/acc-collector.service"; mkdir -p "$(dirname "$U")"
    printf '[Unit]\nDescription=AI Control Center collector\n[Service]\nEnvironment=ACC_HOME=%s\nExecStart=%s collect\nRestart=always\nRestartSec=10\n[Install]\nWantedBy=default.target\n' "$ACC_HOME" "$ACC" > "$U"
    systemctl --user daemon-reload && systemctl --user enable --now acc-collector.service
    record systemd_unit "{\"path\": \"$U\"}"; say "collector running (systemd --user acc-collector)"
  elif [ "$OS" = Darwin ]; then
    PL="$HOME/Library/LaunchAgents/dev.acc.collector.plist"; mkdir -p "$(dirname "$PL")"
    cat > "$PL" <<EOF
<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>Label</key><string>dev.acc.collector</string>
<key>ProgramArguments</key><array><string>$ACC</string><string>collect</string></array>
<key>EnvironmentVariables</key><dict><key>ACC_HOME</key><string>$ACC_HOME</string></dict>
<key>RunAtLoad</key><true/><key>KeepAlive</key><true/></dict></plist>
EOF
    launchctl load "$PL"; record launchd_agent "{\"path\": \"$PL\"}"; say "collector running (launchd dev.acc.collector)"
  else
    warn "no user service manager available; run the collector manually:  $ACC collect"
  fi
fi

# 6) end-to-end check: report a probe activity through the real ingest path
PROBE="$(ACC_HOME="$ACC_HOME" "$ACC" --json tool get_project_tasks '{"projectKey":"__none__"}' 2>&1 || true)"
case "$PROBE" in *NOT_FOUND*|*"\"key\""*|"[]"*) say "tool API reachable (probe ok)";; *) warn "tool probe returned: $(echo "$PROBE" | head -c 200)";; esac

say "done. Add to PATH:  export PATH=\"$ACC_HOME/bin:\$PATH\""
say "report: $REPORT   rollback: $0 --uninstall"
