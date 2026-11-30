#!/usr/bin/env bash
# Dev helper: rebuild backend (unless --no-build) and restart the control plane on :8080.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${1:-}" != "--no-build" ]; then
  cd "$ROOT/backend"
  # fail loudly: never restart an old jar after a broken build
  if ! mvn -q -B package -DskipTests > "$ROOT/.run/build.log" 2>&1; then
    grep -E "ERROR" "$ROOT/.run/build.log" | head -20 >&2; echo "build failed; server NOT restarted (see .run/build.log)" >&2; exit 1
  fi
fi
mkdir -p "$ROOT/.run"
pkill -f "acc-control-plane.jar" || true
sleep 1
mkdir -p "$ROOT/.run"
cd "$ROOT/.run"
ACC_DATA_DIR="$ROOT/.run/data" nohup java -jar "$ROOT/backend/target/acc-control-plane.jar" > app.log 2>&1 &
for i in $(seq 1 60); do curl -sf localhost:8080/api/v1/health >/dev/null && echo "control plane up" && exit 0; sleep 1; done
echo "control plane failed to start; see $ROOT/.run/app.log" >&2; exit 1
