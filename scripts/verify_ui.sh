#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
RR_UI_PROJECT="rr-ui-test-$(openssl rand -hex 6)"
RR_UI_PORT=${RR_TEST_UI_PORT:-18443}
RR_UID=$(id -u)
RR_GID=$(id -g)
export RR_UI_PROJECT RR_UI_PORT RR_UID RR_GID
# Compose names isolate volumes, but the web process also bind-mounts the JAR
# and frontend. Build in a private tree so a test cannot replace either live file.
root=$PWD
mkdir -p .rr-local
work=$(mktemp -d "$root/.rr-local/$RR_UI_PROJECT.XXXXXX")
cleanup() {
  cd "$work"
  if [ -f .rr-local/demo.env ]; then
    docker compose -p "$RR_UI_PROJECT" -f compose.yaml -f compose.ui.yaml --env-file .rr-local/demo.env down -v --rmi local
  fi
  if [ -n "${RR_UI_SHOTS:-}" ]; then
    for shot in .rr-local/*.png; do
      if [ -f "$shot" ]; then cp "$shot" "$root/.rr-local/"; fi
    done
  fi
  cd "$root"
  rm -rf "$work"
}
trap cleanup EXIT
mkdir "$work/backend" "$work/frontend" "$work/scripts" "$work/infra"
cp -R compose.yaml compose.ui.yaml fixtures contracts "$work/"
cp -R infra/postgres "$work/infra/"
cp -R backend/src backend/.mvn backend/mvnw backend/pom.xml "$work/backend/"
cp -R frontend/src frontend/test frontend/index.html frontend/package*.json frontend/tsconfig.json "$work/frontend/"
cp scripts/ui.sh scripts/uat_receipts.py scripts/backup.mjs scripts/check_m2_restore.py scripts/check_audit_permissions.sql "$work/scripts/"
cd "$work"
./scripts/ui.sh up
python3 scripts/uat_receipts.py
(cd frontend && npm run test:browser)
python3 scripts/check_m2_restore.py
mv .rr-local/restore-report.json "$root/.rr-local/restore-report.json"
