#!/usr/bin/env bash
# Restore a dump into a database (stop the control plane first; Flyway history is part of the dump).
#   ACC_PGURL=postgresql://acc:acc@localhost:5432/acc scripts/restore.sh backups/acc-....dump
set -euo pipefail
URL="${ACC_PGURL:-postgresql://acc:acc@localhost:5432/acc}"; F="${1:?dump file}"
pg_restore --clean --if-exists --no-owner --single-transaction --dbname "$URL" "$F"
echo "restored $F"
