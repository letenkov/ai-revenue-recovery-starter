#!/bin/sh
# Disposable copies keep benchmark credentials, assets and volumes away from the demo.
set -eu
umask 022
cd "$(dirname "$0")/.."
root=$PWD
RR_UI_PROJECT="rr-load-$(openssl rand -hex 6)"
RR_UID=$(id -u)
RR_GID=$(id -g)
export RR_UI_PROJECT RR_UID RR_GID RR_UI_PORT="${RR_TEST_UI_PORT:-18449}"
export DB_PORT=0 DB_USER=app DB_NAME=revenue_recovery
unset DB_PASSWORD POSTGRES_PASSWORD MIGRATOR_PASSWORD RR_API_IDENTITIES RR_TLS_PASSWORD
mkdir -p .rr-local
work=$(mktemp -d "$root/.rr-local/$RR_UI_PROJECT.XXXXXX")
compose() {
  docker compose -p "$RR_UI_PROJECT" --env-file .rr-local/demo.env -f compose.yaml -f compose.ui.yaml "$@"
}
cleanup() {
  cd "$work"
  if [ -f worker.id ]; then docker stop "$(cat worker.id)" >/dev/null || true; fi
  if [ -f .rr-local/demo.env ]; then compose down -v --rmi local --remove-orphans; fi
  cd "$root"
  rm -rf "$work"
}
trap cleanup EXIT
mkdir "$work/backend" "$work/frontend" "$work/scripts" "$work/infra" "$work/.rr-local"
cp -R compose.yaml compose.ui.yaml fixtures contracts "$work/"
cp -R infra/postgres "$work/infra/"
cp -R backend/src backend/.mvn backend/mvnw backend/pom.xml "$work/backend/"
cp -R frontend/src frontend/test frontend/index.html frontend/package*.json frontend/tsconfig.json "$work/frontend/"
cp scripts/ui.sh scripts/demo_more.py scripts/load_baseline.py "$work/scripts/"
cd "$work"
umask 077
python3 scripts/load_baseline.py prepare
if ! ./scripts/ui.sh up; then
  compose logs --tail 12 postgres >&2
  exit 1
fi
web=$(compose ps -q web)
compose run --rm --no-deps -d web > worker.id
db=$(compose ps -q postgres)
worker=$(cat worker.id)
docker update --cpuset-cpus 0-3 --memory 6g --memory-swap 6g "$db" >/dev/null
docker update --cpuset-cpus 0-3 --memory 5g --memory-swap 5g "$web" "$worker" >/dev/null
docker inspect --format '{{.HostConfig.CpusetCpus}} {{.HostConfig.Memory}} {{.HostConfig.MemorySwap}}' \
  "$db" "$web" "$worker" > limits.txt
python3 scripts/load_baseline.py measure
mv .rr-local/load-report.json "$root/.rr-local/load-report.json"
