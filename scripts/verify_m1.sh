#!/bin/sh
# Local M1 acceptance on synthetic fixtures, with a fresh PostgreSQL volume.
set -eu
cd "$(dirname "$0")/.."
python3 scripts/verify_fixtures.py
cmp prompts/investigate.md backend/src/main/resources/investigate.md
project="rr-m1-$(openssl rand -hex 6)"
export DB_PORT=0 DB_USER=app DB_NAME=revenue_recovery
DB_PASSWORD=$(openssl rand -hex 24)
POSTGRES_PASSWORD=$(openssl rand -hex 24)
MIGRATOR_PASSWORD=$(openssl rand -hex 24)
export DB_PASSWORD POSTGRES_PASSWORD MIGRATOR_PASSWORD
compose() {
  docker compose -f compose.yaml -p "$project" "$@"
}
trap 'compose down -v --rmi local' EXIT
compose up -d --build --wait --wait-timeout 90

set --
if [ -n "${RR_MAVEN_OFFLINE_REPO:-}" ]; then
  test -d "$RR_MAVEN_OFFLINE_REPO" || { echo 'Missing Maven cache directory' >&2; exit 1; }
  set -- -v "$RR_MAVEN_OFFLINE_REPO:/maven-cache:ro" -e RR_MAVEN_OFFLINE=1
fi
docker run --rm -i "$@" --network "${project}_default" \
  -v "$PWD/contracts:/work/contracts:ro" -v "$PWD/backend:/source:ro" -v "$PWD/fixtures:/work/fixtures:ro" -w /work/backend \
  -e DB_USER -e DB_PASSWORD -e MIGRATOR_PASSWORD \
  -e DB_URL=jdbc:postgresql://postgres:5432/revenue_recovery \
  -e RR_TEST_DB_URL=jdbc:postgresql://postgres:5432/recovery_test \
  maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e \
  sh -es <<'JAVA'
cp -R /source/src /source/.mvn /source/mvnw /source/pom.xml .
set --
if [ "${RR_MAVEN_OFFLINE:-0}" = 1 ]; then
  set -- -o -Dmaven.repo.local=/maven-cache
fi
SPRING_FLYWAY_USER=rr_migrator SPRING_FLYWAY_PASSWORD="$MIGRATOR_PASSWORD" ./mvnw "$@" -B -ntp -V clean verify
for suite in TermExtractionTest CoreTest PostgresTest JobApiTest ContractTextTest M3EvaluationTest; do
  grep -E '^Tests run: [1-9][0-9]*, Failures: 0, Errors: 0, Skipped: 0,' "target/surefire-reports/recovery.$suite.txt"
done
jar=target/revenue-recovery-0.1.0.jar
for pass in 1 2; do
  DB_USER=rr_migrator DB_PASSWORD="$MIGRATOR_PASSWORD" java -jar "$jar" migrate
done
unset MIGRATOR_PASSWORD
export RR_TENANT=DEMO RR_ACTOR=demo-admin RR_ROLE=ADMIN
cli() { java -jar "$jar" "$@"; }
cli validate ../fixtures
cli import ../fixtures
cli import ../fixtures
export RR_ACTOR=demo-controller RR_ROLE=CONTROLLER
cli inspect DEMO-2026-11 C-A C-A-V1
cli approve DEMO-2026-11 C-A C-A-V1 "$(cat ../fixtures/contracts/C-A.md)" "Synthetic M1 check"
export RR_ACTOR=demo-analyst RR_ROLE=ANALYST
cli run DEMO-2026-11
cli run DEMO-2026-11
JAVA

for db in recovery_test revenue_recovery; do
  compose exec -T postgres psql -X -U app -d "$db" < scripts/check_audit_permissions.sql
  versions=$(compose exec -T postgres psql -XAt -U rr_migrator -d "$db" -c \
    "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success")
  test "$versions" = "1,2,3,4,5,6,7"
done
compose exec -T postgres psql -X -v ON_ERROR_STOP=1 -U app -d revenue_recovery <<'SQL'
do $$
begin
  if (select count(*) from snapshot) <> 1
     or (select count(*) from import_job) <> 1
     or (select count(*) from calculation) <> 8
     or (select count(*) from calculation where outcome='BLOCKED') <> 7
     or (select count(*) from finding) <> 1
     or not exists (select 1 from finding f join calculation c
                    on c.tenant=f.tenant and c.id=f.current_revision
                    where f.tenant='DEMO' and f.contract_id='C-A' and f.row_version=0
                      and c.outcome='CANDIDATE' and c.gap=117500.00)
     or (select count(*) from audit_event where action='RECONCILE') <> 2
  then raise exception 'Unexpected CLI result after replay';
  end if;
end $$;
SQL
echo 'PASS: M1 build, integration tests, migrations, audit permissions and CLI replay'
