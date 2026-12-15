#!/bin/sh
# Isolated Compose project with a random host port and disposable volume.
set -eu
cd "$(dirname "$0")/.."
project="rr-check-$(openssl rand -hex 6)"
export DB_PORT=0 DB_USER=app DB_NAME=revenue_recovery
DB_PASSWORD=$(openssl rand -hex 24)
POSTGRES_PASSWORD=$(openssl rand -hex 24)
export DB_PASSWORD POSTGRES_PASSWORD

compose() {
  docker compose -f compose.yaml -p "$project" "$@"
}
trap 'compose down -v --rmi local' EXIT
compose up --build --wait --wait-timeout 90
compose exec -T postgres sh -ec '
  export PGHOST=127.0.0.1 PGUSER="$DB_USER" PGPASSWORD="$DB_PASSWORD"
  test "$(psql -XAt -d "$DB_NAME" -c "SHOW is_superuser")" = off
  psql -X -v ON_ERROR_STOP=1 -d "$DB_NAME" -c "CREATE TABLE public.smoke(id integer)"
  psql -X -v ON_ERROR_STOP=1 -d recovery_test -c "CREATE TABLE public.smoke(id integer)"
'
compose up --force-recreate --wait --wait-timeout 90
compose exec -T postgres sh -ec '
  PGPASSWORD="$DB_PASSWORD" psql -X -h 127.0.0.1 -U "$DB_USER" -d "$DB_NAME" -c "SELECT * FROM public.smoke"
'
