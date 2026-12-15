# Operations runbook and observability

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Metrics: import errors/count/duration, DQ blocked by reason, reconciliation duration and findings, job queue age, model latency/tokens/cost, tool errors and budget exhaustion, audit failures, storage capacity. Structured logs correlation_id, tenant pseudonym, job_id, safe error code; no raw sensitive payload. Trace external calls and job span; alert on repeated job failures, blocked rate spike, backup failure, auth anomalies.

| Incident | First response |
|---|---|
| Import failure | Check report and checksum; correct source, re-upload new snapshot |
| Duplicate findings | Stop run, verify key/input hash, never delete evidence manually |
| LLM unavailable | Disable AI, manual workflow continues |
| Wrong amount | Freeze affected rule version, preserve cases, re-run after review |
| Suspected breach | Isolate, revoke tokens, preserve audit, contact owner |
| Database loss | Restore DB + matching document snapshot, validate hashes, run golden smoke |

Daily backup proposed: encrypted DB dump + object manifest/files, access-restricted separate storage. Verify restore into isolated environment before pilot and periodically; record elapsed time and lost interval. No real data in support tickets. Postmortem covers impact, cause, remediation, owner and due date.
