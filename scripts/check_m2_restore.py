"""Recover an isolated synthetic UI project into a fresh PostgreSQL cluster."""
import csv
from datetime import datetime, timezone
import hashlib
import io
import json
import os
from pathlib import Path
import re
import secrets
import ssl
import subprocess
import time
import urllib.error
import urllib.request


def check(condition, message):
    if not condition:
        raise AssertionError(message)


project = os.environ.get("RR_UI_PROJECT", "")
check(re.fullmatch(r"rr-ui-test-[0-9a-f]{12}", project), "Requires the isolated verify_ui.sh project")
check(Path.cwd().name.startswith(project + "."), "Expected a temporary verify_ui.sh directory")
target = "rr-restore-" + secrets.token_hex(6)
database = "revenue_recovery"
compose_files = ["-f", "compose.yaml", "-f", "compose.ui.yaml", "--env-file", ".rr-local/demo.env"]


# The second project has a separate network, volume and fresh database logins.
def command(cluster, *args, data=b""):
    check(cluster in (project, target), "Unknown project")
    env = os.environ.copy()
    for name in ("RR_API_IDENTITIES", "RR_TLS_PASSWORD", "DB_PASSWORD", "POSTGRES_PASSWORD", "MIGRATOR_PASSWORD"):
        env.pop(name, None)
    if cluster == target:
        env.update(passwords)
    env.update(DB_PORT="0", DB_USER="app", DB_NAME=database)
    return subprocess.run(["docker", "compose", "-p", cluster, *compose_files, *args],
                          env=env, input=data, stdout=subprocess.PIPE, check=True).stdout


def run(cluster, *args, data=b""):
    return command(cluster, "exec", "-T", *args, data=data)


def sql(cluster, query, user="app"):
    return run(cluster, "postgres", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", user, "-d", database,
               data=query.encode()).decode().strip()


def verify(db):
    sql(db, Path("scripts/check_audit_permissions.sql").read_text())
    actual = sql(db, """
        copy (
          select distinct on (c.contract_id) c.contract_id,c.outcome,c.expected,c.invoiced,c.gap,c.reason
          from calculation c join audit_event a on a.tenant=c.tenant and a.resource=c.id::text
          where a.action='CALCULATION' and c.tenant='DEMO' and c.period='2026-11'
          order by c.contract_id,a.id desc
        ) to stdout with csv;
    """)
    with Path("fixtures/expected.csv").open(newline="", encoding="utf-8") as source:
        expected = list(csv.reader(source))[1:]
    check(len(expected) == 8 and list(csv.reader(io.StringIO(actual))) == sorted(expected),
          f"{db} differs from golden CSV:\n{actual}")
    reviews = sql(db, """
        select f.contract_id,r.decision,r.confirmed_amount,count(p.allocation_id),coalesce(sum(p.amount),0)
        from finding f join finding_review r
          on (f.tenant,f.id,f.current_revision)=(r.tenant,r.finding_id,r.revision_id)
        left join recovery_allocation p on (p.tenant,p.finding_id)=(f.tenant,f.id)
        where f.tenant='DEMO' and f.period='2026-11'
        group by f.contract_id,r.decision,r.confirmed_amount order by f.contract_id;
    """)
    check(reviews.splitlines() == ["C-A|CONFIRM|100000.01|2|100000.01", "C-E|REJECT|0.00|0|0"],
          f"{db} unexpected review or allocation totals: {reviews}")
    audit = sql(db, """
        select action,count(*) from audit_event where tenant='DEMO'
          and action in ('FINDING_CONFIRMED','FINDING_REJECTED','RECOVERY_RECORDED')
        group by action order by action;
    """)
    check(audit.splitlines() == ["FINDING_CONFIRMED|1", "FINDING_REJECTED|1", "RECOVERY_RECORDED|2"],
          f"{db} unexpected audit counts: {audit}")
    files = sql(db, """
        with inventory as (
          select tenant,snapshot_id,jsonb_object_agg(name,digest) as hashes,
                 bool_and(encode(sha256(content),'hex')=digest) as valid
          from source_file group by tenant,snapshot_id
        )
        select count(*) > 0 and bool_and(coalesce(i.valid and s.digest=f.digest
                and i.hashes - 'manifest.json' = (convert_from(f.content,'UTF8')::jsonb -> 'files'), false))
        from snapshot s left join inventory i on (i.tenant,i.snapshot_id)=(s.tenant,s.id)
        left join source_file f on (f.tenant,f.snapshot_id,f.name)=(s.tenant,s.id,'manifest.json');
    """)
    check(files == "t", "Snapshot, manifest or document hash mismatch")
    # Include every row (including audit, source bytes, approvals and AI history).
    fingerprints = sql(db, r"""
        select format('select %L, count(*), encode(sha256(convert_to(coalesce(string_agg(h, %L order by h), %L), %L)), %L)
          from (select encode(sha256(convert_to(row_to_json(t)::text, %L)), %L) h from public.%I t) r',
          tablename, '', '', 'UTF8', 'hex', 'UTF8', 'hex', tablename)
        from pg_tables where schemaname='public' order by tablename
        \gexec
    """, "rr_migrator")
    check("audit_event|" in fingerprints and "source_file|" in fingerprints, "Missing table fingerprints")
    return fingerprints


def export(cluster, finding, revision):
    return run(cluster, "-e", "RR_TENANT=DEMO", "-e", "RR_ROLE=AUDITOR", "-e", "RR_ACTOR=demo-auditor",
               "web", "java", "-jar", "/app.jar", "export", finding, revision)


def dashboard():
    # The disposable local TLS certificate is self-signed. Never send the token through a proxy.
    client = urllib.request.build_opener(urllib.request.ProxyHandler({}),
        urllib.request.HTTPSHandler(context=ssl._create_unverified_context()))
    url = "https://127.0.0.1:" + os.environ["RR_UI_PORT"] + "/api/v1/dashboard?period=2026-11"
    req = urllib.request.Request(url, headers={"Authorization": "Bearer " + Path(".rr-local/AUDITOR").read_text().strip()})
    for _ in range(60):
        try:
            with client.open(req, timeout=5) as response:
                return json.load(response)
        except urllib.error.HTTPError:
            raise
        except (urllib.error.URLError, ConnectionError):
            time.sleep(1)
    raise RuntimeError("Dashboard unavailable")


def cluster_id(cluster):
    return sql(cluster, "select system_identifier from pg_control_system()", "postgres")


def audit_count(cluster):
    return int(sql(cluster, "select count(*) from audit_event"))


def drill():
    ids = sql(project, "select id,current_revision from finding where tenant='DEMO' "
              "and contract_id='C-A' and period='2026-11';").split("|")
    original = export(project, *ids)
    card = json.loads(original)
    check(card["potential"] == "117500.00" and card["revisionId"] == ids[1] and card["evidence"],
          "Missing original C-A calculation or evidence")
    expected = dashboard()
    check(bool(expected), "Missing dashboard")
    source_id = cluster_id(project)
    baseline = verify(project)
    count = audit_count(project)
    print("PASS: eight golden outcomes, current reviews, ledger and audit after UI scenario", flush=True)

    key = Path("backup.key")
    archive = Path(".rr-local/backup.rrpg")
    key.write_bytes(secrets.token_bytes(32))
    crypto = ["node", "scripts/backup.mjs"]
    snapshot = datetime.now(timezone.utc).isoformat()
    started = time.monotonic()
    data = run(project, "postgres", "pg_dump", "-Fc", "-U", "rr_migrator", "-d", database)
    archive.write_bytes(subprocess.run([*crypto, "seal", key], input=data, stdout=subprocess.PIPE, check=True).stdout)
    del data
    backup_seconds = time.monotonic() - started
    check(verify(project) == baseline, "Source changed during backup")
    # Prove a committed post-backup event is outside the recovery point.
    export(project, *ids)
    check(audit_count(project) == count + 1, "Expected one post-backup audit event")
    incident = time.monotonic()
    command(project, "stop", "web", "postgres")
    command(target, "up", "--build", "-d", "--wait", "--wait-timeout", "90", "postgres")
    check(source_id != cluster_id(target), "Expected a new PostgreSQL cluster")
    check(sql(target, "select count(*) from pg_tables where schemaname='public'") == "0",
          "Refusing to overwrite an existing database")
    encrypted = archive.read_bytes()
    restored = subprocess.run([*crypto, "open", key], input=encrypted, stdout=subprocess.PIPE, check=True).stdout
    run(target, "postgres", "pg_restore", "--single-transaction", "-U", "rr_migrator", "-d", database,
        data=restored)
    check(verify(target) == baseline and audit_count(target) == count, "Restored data differs from backup")
    command(target, "run", "--rm", "--no-deps", "migrate")
    command(target, "up", "-d", "--no-deps", "web")
    check(dashboard() == expected, "Dashboard differs after restore")
    check(original == export(target, *ids), "C-A export differs after restore")
    check(audit_count(target) == count + 2, "Restored application failed to append audit events")
    elapsed = time.monotonic() - incident
    age = incident - started
    report = dict(scope="synthetic-local", backupStartUtc=snapshot, backupSeconds=round(backup_seconds, 3),
                  recoveryPointAgeSeconds=round(age, 3), recoverySeconds=round(elapsed, 3),
                  archiveBytes=len(encrypted), archiveSha256=hashlib.sha256(encrypted).hexdigest(),
                  tables=len(baseline.splitlines()), auditRows=count, excludedAuditRows=1,
                  withinProposedTargets=age <= 86400 and elapsed <= 14400)
    print("RA12", json.dumps(report), flush=True)
    check(report["withinProposedTargets"], "Proposed recovery targets exceeded")
    Path(".rr-local/restore-report.json").write_text(json.dumps(report, indent=2) + "\n")
    print("PASS: separate cluster, restored audit, permissions, golden outcomes, ledger, dashboard and C-A export")


os.umask(0o077)
passwords = {name: secrets.token_hex(24) for name in ("DB_PASSWORD", "MIGRATOR_PASSWORD", "POSTGRES_PASSWORD")}
try:
    drill()
finally:
    command(target, "down", "-v", "--rmi", "local")
