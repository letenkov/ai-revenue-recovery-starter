#!/bin/sh
# One-time transition for the original two-database Compose cluster only.
set -eu
cd "$(dirname "$0")/.."
docker compose exec -T postgres sh -ec '
  test -n "$MIGRATOR_PASSWORD" && test "$MIGRATOR_PASSWORD" != "$DB_PASSWORD" &&
    test "$MIGRATOR_PASSWORD" != "$POSTGRES_PASSWORD" || exit 1
  exec psql -X -U postgres -d postgres -v ON_ERROR_STOP=1
' <<'SQL'
\getenv app_user DB_USER
\getenv migrator_password MIGRATOR_PASSWORD
\getenv app_db DB_NAME
select count(*) = 2 as legacy_cluster from pg_database
where datname in (:'app_db', 'recovery_test') and pg_get_userbyid(datdba) = :'app_user' \gset
\if :legacy_cluster
\else
  do $$ begin raise exception 'Expected both original databases owned by DB_USER'; end $$;
\endif
begin;
create role rr_migrator login password :'migrator_password';
create role rr_runtime nologin;
grant rr_runtime to :"app_user";
commit;
SQL
for target in app test; do
  docker compose exec -T postgres sh -ec '
    db="$DB_NAME"
    if [ "$1" = test ]; then db=recovery_test; fi
    exec psql -X -U postgres -d "$db" -v ON_ERROR_STOP=1
  ' sh "$target" <<'SQL'
begin;
alter database :"DBNAME" owner to rr_migrator;
alter table if exists public.flyway_schema_history owner to rr_migrator;
alter table if exists public.import_job owner to rr_migrator;
alter table if exists public.snapshot owner to rr_migrator;
alter table if exists public.source_file owner to rr_migrator;
alter table if exists public.term_approval owner to rr_migrator;
alter table if exists public.calculation owner to rr_migrator;
alter table if exists public.finding owner to rr_migrator;
alter table if exists public.audit_event owner to rr_migrator;
select 'alter function public.reject_mutation() owner to rr_migrator'
where to_regprocedure('public.reject_mutation()') is not null \gexec
commit;
SQL
done
