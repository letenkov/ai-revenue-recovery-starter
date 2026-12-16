#!/bin/sh
# Compare two trusted application JARs on a disposable V7 database.
set -eu
cd "$(dirname "$0")/.."
if [ "$#" -ne 2 ] || ! test -f "$1" || ! test -f "$2"; then
  echo "Usage: $0 previous.jar current.jar (paths from project root)" >&2
  exit 2
fi
project="rr-upgrade-$(openssl rand -hex 6)"
export DB_PORT=0 DB_USER=app DB_NAME=revenue_recovery
DB_PASSWORD=$(openssl rand -hex 24)
POSTGRES_PASSWORD=$(openssl rand -hex 24)
MIGRATOR_PASSWORD=$(openssl rand -hex 24)
export DB_PASSWORD POSTGRES_PASSWORD MIGRATOR_PASSWORD
compose() {
  docker compose -p "$project" -f compose.yaml "$@"
}
trap 'compose down -v --rmi local' EXIT
compose up --build -d --wait --wait-timeout 90
cli() {
  role=$1
  shift
  echo "$role $1 ($DB_USER)" >&2
  docker run --rm --network "${project}_default" \
    -v "$PWD/fixtures:/fixtures:ro" -v "$jar:/app.jar:ro" \
    -e DB_URL=jdbc:postgresql://postgres:5432/revenue_recovery -e DB_USER -e DB_PASSWORD \
    -e RR_TENANT=DEMO -e RR_ACTOR="upgrade-$role" -e RR_ROLE="$role" -e LOGGING_LEVEL_ROOT=OFF \
    maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e \
    java -jar /app.jar "$@"
}
sql() {
  compose exec -T postgres psql -XAt -v ON_ERROR_STOP=1 -U app -d revenue_recovery -c "$1"
}
original=
for file in "$1" "$2"; do
  case "$file" in
    /*) jar=$file ;;
    *) jar=$PWD/$file ;;
  esac
  (export DB_USER=rr_migrator DB_PASSWORD="$MIGRATOR_PASSWORD"; cli ADMIN migrate)
  if [ -z "${original:-}" ]; then
    cli ADMIN import /fixtures
    cli CONTROLLER approve DEMO-2026-11 C-A C-A-V1 "$(cat fixtures/contracts/C-A.md)" "Synthetic upgrade check"
  fi
  cli ANALYST run DEMO-2026-11
  test "$(sql 'select count(*) from calculation')" = 8
  finding=$(sql "select id from finding where tenant='DEMO' and contract_id='C-A'")
  revision=$(sql "select current_revision from finding where tenant='DEMO' and contract_id='C-A'")
  card=$(cli AUDITOR export "$finding" "$revision")
  printf '%s' "$card" | python3 -c 'import json,sys; c=json.load(sys.stdin); sys.exit(0 if c["potential"]=="117500.00" and c["evidence"] else 1)'
  if [ -n "${original:-}" ]; then test "$original" = "$card"; fi
  original=$card
done
echo 'PASS: V7 replay, unchanged C-A revision, amounts and evidence export'
