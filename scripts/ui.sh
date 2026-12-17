#!/bin/sh
# Isolated synthetic Compose project. Never source project .env credentials.
set -eu
cd "$(dirname "$0")/.."
umask 077
mode=${1:-up}
case "$mode" in compose-demo|compose-token) ;; *) mkdir -p .rr-local/build ;; esac
export DB_USER=app DB_NAME=revenue_recovery DB_PORT=0
RR_UID=$(id -u)
RR_GID=$(id -g)
export RR_UID RR_GID
image=maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e
compose() {
  if [ "$mode" = compose-demo ] || [ "$mode" = compose-token ]; then
    docker compose -f compose.demo.yaml "$@"
    return
  fi
  docker compose --env-file .rr-local/demo.env -p "${RR_UI_PROJECT:-rr-local-ui}" -f compose.yaml -f compose.ui.yaml "$@"
}
prepare() {
  python3 - <<'PY'
import hashlib, json, secrets, zipfile
from pathlib import Path

root = Path('.rr-local')
env = root / 'demo.env'
if not env.exists():
    identities = []
    for role in ('ADMIN','CONTROLLER','ANALYST','AUDITOR'):
        token = role + '-' + secrets.token_hex(32)
        (root / role).write_text(token + '\n')
        identities.append(dict(tenant='DEMO',actor='demo-'+role.lower(),role=role,
                               sha256=hashlib.sha256(token.encode()).hexdigest()))
    with env.open('x') as out:
        for name in ('POSTGRES_PASSWORD','MIGRATOR_PASSWORD','DB_PASSWORD','RR_TLS_PASSWORD'):
            print(name+'='+secrets.token_hex(24),file=out)
        print("RR_API_IDENTITIES='"+json.dumps(identities)+"'",file=out)
with zipfile.ZipFile(root/'demo.zip','w',zipfile.ZIP_DEFLATED) as z:
    for name in ['manifest.json', *json.loads(Path('fixtures/manifest.json').read_text())['files']]:
        z.write(Path('fixtures')/name,name)
PY
  if [ ! -f .rr-local/server.p12 ]; then
    docker run --rm --user "$RR_UID:$RR_GID" --env-file .rr-local/demo.env -v "$PWD/.rr-local:/out" "$image" \
      keytool -genkeypair -alias local -keystore /out/server.p12 -storetype PKCS12 \
      -storepass:env RR_TLS_PASSWORD -keyalg RSA -dname CN=localhost -ext SAN=ip:127.0.0.1 -validity 365
  fi
}
build() {
  (cd frontend && npm ci --no-audit --no-fund && npm test && npm run build)
  set --
  if [ -n "${RR_MAVEN_OFFLINE_REPO:-}" ]; then
    test -d "$RR_MAVEN_OFFLINE_REPO"
    set -- -v "$RR_MAVEN_OFFLINE_REPO:/cache:ro" -e OFFLINE=1
  fi
  docker run --rm "$@" -v "$PWD/backend:/src:ro" -v "$PWD/.rr-local/build:/out" -w /build "$image" sh -ec '
    cp -R /src/src /src/.mvn /src/mvnw /src/pom.xml .
    set --
    if [ "${OFFLINE:-0}" = 1 ]; then set -- -o -Dmaven.repo.local=/cache; fi
    ./mvnw "$@" -B -ntp -DskipTests clean package
    cp target/revenue-recovery-0.1.0.jar /out/next.jar
    chmod 644 /out/next.jar
    mv /out/next.jar /out/app.jar'
  mv .rr-local/build/app.jar .rr-local/app.jar
}
unset DB_PASSWORD POSTGRES_PASSWORD MIGRATOR_PASSWORD RR_API_IDENTITIES RR_TLS_PASSWORD
case "$mode" in
  compose-demo|compose-token)
    for service in postgres web; do
      if [ "$(compose ps --format '{{.Health}}' "$service")" != healthy ]; then
        echo "Стенд не готов ($service). Выполните docker compose -f compose.demo.yaml up -d --build --wait" >&2
        exit 1
      fi
    done ;;
esac
case "$mode" in
  compose-token)
    role=${2:-ANALYST}
    case "$role" in
      ADMIN|CONTROLLER|ANALYST|AUDITOR) compose run --rm --no-deps -T --entrypoint cat init "/private/current/$role" ;;
      *) echo "Укажите ADMIN, CONTROLLER, ANALYST или AUDITOR" >&2; exit 2 ;;
    esac ;;
  up)
    prepare
    build
    compose up -d --build --force-recreate web
    url="https://127.0.0.1:${RR_UI_PORT:-8443}/index.html"
    for i in $(seq 1 60); do
      if curl -kfs "$url" >/dev/null; then echo "$url"; exit 0; fi
      sleep 1
    done
    echo "Web startup failed" >&2
    exit 1 ;;
  down) compose down ;;
  demo|compose-demo)
    # Seed only the synthetic C-A example. Do not review the resulting finding.
    demo_cli() {
      role=$1
      shift
      compose run --rm --no-deps -T -v "$PWD/fixtures:/fixtures:ro" -e RR_TENANT=DEMO \
        -e RR_ROLE="$role" -e RR_ACTOR="fixture-$role" -e LOGGING_LEVEL_ROOT=OFF web "$@"
    }
    demo_cli ADMIN import /fixtures
    demo_cli CONTROLLER approve DEMO-2026-11 C-A C-A-V1 \
      'Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок. Каждая принятая заявка сверх лимита оплачивается по 2500.00 RUB.' \
      'Синтетический пример C-A для демонстрации интерфейса'
    demo_cli ANALYST run DEMO-2026-11 ;;
  demo-more)
    python3 scripts/demo_more.py docker compose --env-file .rr-local/demo.env \
      -p "${RR_UI_PROJECT:-rr-local-ui}" -f compose.yaml -f compose.ui.yaml ;;
  tools)
    compose exec -T -e RR_TENANT=DEMO -e RR_ACTOR=demo-analyst -e RR_ROLE=ANALYST \
      web java -jar /app.jar "$@" ;;
  inspect|draft|extract)
    compose exec -T -e RR_TENANT=DEMO -e RR_ACTOR=demo-controller -e RR_ROLE=CONTROLLER \
      -e LOGGING_LEVEL_ROOT=OFF web java -jar /app.jar "$@" ;;
  *) echo "Usage: $0 up|down|demo|compose-demo|compose-token [ROLE]|demo-more|inspect ...|draft ...|extract ...|tools findingId revisionId" >&2; exit 2 ;;
esac
