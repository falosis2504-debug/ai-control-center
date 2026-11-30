#!/usr/bin/env bash
# Logical backup of the control plane database (custom format, compressed). Keeps the last $KEEP dumps.
#   ACC_PGURL=postgresql://acc:acc@localhost:5432/acc scripts/backup.sh [backup-dir]
set -euo pipefail
URL="${ACC_PGURL:-postgresql://acc:acc@localhost:5432/acc}"; DIR="${1:-./backups}"; KEEP="${KEEP:-14}"
mkdir -p "$DIR"; F="$DIR/acc-$(date +%Y%m%d-%H%M%S).dump"
pg_dump --format=custom --no-owner --file "$F" "$URL"
chmod 600 "$F"; echo "backup: $F ($(du -h "$F" | cut -f1))"
ls -1t "$DIR"/acc-*.dump | tail -n +$((KEEP + 1)) | xargs -r rm -f
