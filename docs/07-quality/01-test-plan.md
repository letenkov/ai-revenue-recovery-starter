# Test strategy and acceptance

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Unit: BR-01…10, rounding, date boundary, status exclusions, empty coverage, idempotency keys, no double count. Integration: migrations, snapshot atomicity, tenant isolation, concurrent recovery, role permissions, evidence hash verification, provider failure, job retry. API: schema, 401/403/404/409/422, pagination/limits, idempotency. UI: upload/report, blocked cases, approve/reject, stale version, recovery, keyboard. AI: exact schema, abstention, evidence span, injection, denied tool, budget. Performance: NFR synthetic baseline. Security: OWASP-oriented access checks, malicious file, secret scan, no external egress in CI.

Golden dataset is tiny smoke set; expand via labelled discovery examples. Acceptance: all P0 tests pass, no critical/high unmitigated security issues, no incorrect deterministic amounts, approved evidence refs and permissions; AI gates in 04-ai/04-evals; recovery accounting verified; tested backup/restore. Record actual test commands and results. Do not label unimplemented tests passed.
