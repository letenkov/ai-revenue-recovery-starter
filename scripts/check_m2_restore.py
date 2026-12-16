"""Check the disposable UI database after Chrome exits and replay an export from its copy."""
import csv
import io
import json
import os
from pathlib import Path
import re
import subprocess


def check(condition, message):
    if not condition:
        raise AssertionError(message)


project = os.environ.get("RR_UI_PROJECT", "")
check(re.fullmatch(r"rr-ui-test-[0-9a-f]{12}", project), "Requires the isolated verify_ui.sh project")
compose = ["docker", "compose", "-p", project, "-f", "compose.yaml", "-f", "compose.ui.yaml",
           "--env-file", ".rr-local/demo.env", "exec", "-T"]


def run(*args, data=b""):
    return subprocess.run([*compose, *args], input=data, stdout=subprocess.PIPE, check=True).stdout


def sql(db, query):
    return run("postgres", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "app", "-d", db,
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
    return sql(db, "select row_to_json(a) from audit_event a order by tenant,id;")


def export(db, finding, revision):
    return run("-e", "DB_URL=jdbc:postgresql://postgres:5432/" + db, "-e", "RR_TENANT=DEMO",
               "-e", "RR_ROLE=AUDITOR", "-e", "RR_ACTOR=demo-auditor", "web",
               "java", "-jar", "/app.jar", "export", finding, revision)


source, target = "revenue_recovery", "recovery_test"
ids = sql(source, "select id,current_revision from finding where tenant='DEMO' "
                  "and contract_id='C-A' and period='2026-11';").split("|")
original = export(source, *ids)
card = json.loads(original)
check(card["potential"] == "117500.00" and card["revisionId"] == ids[1] and card["evidence"],
      "Missing original C-A calculation or evidence")
events = verify(source)
print("PASS: eight golden outcomes, current reviews, ledger and audit after UI scenario", flush=True)

# The fresh test cluster already has matching roles and an empty database. Never clean an existing DB.
dump = run("postgres", "pg_dump", "-Fc", "-U", "rr_migrator", "-d", source)
run("postgres", "pg_restore", "--single-transaction", "-U", "rr_migrator", "-d", target, data=dump)
check(events == verify(target), "Audit differs after restore")
check(original == export(target, *ids), "C-A export differs after restore")
print("PASS: restored audit, permissions, golden outcomes, ledger and byte-identical C-A export")
