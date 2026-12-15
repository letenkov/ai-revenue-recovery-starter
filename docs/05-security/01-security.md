# Security, IAM and data governance

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Threats: cross-tenant access, data exfiltration to model, malicious file, injection, privilege escalation, stale approval, replay, evidence tampering. Controls: server-derived tenant with composite FK and repository filter, deny-by-default RBAC; defense-in-depth RLS if validated with pooled connections; TLS, encrypted storage, secrets manager, audit append-only, SHA-256, least privilege and dependency scanning.

Roles: ADMIN manages imports/users; ANALYST views evidence and runs agent; CONTROLLER approves terms/findings/recovery; AUDITOR reads assigned tenant. Admin not automatically controller. Authentication via Spring Security; local dev only synthetic identities; prod identity provider and access lifecycle approved by customer. Upload size/type caps (proposed 25 MB), archive/decompression limits, malware screening in pilot, no macros execution. LLM egress allowlist, minimal/redacted data, no training/retention assumptions; review provider terms. Logs never include raw documents, secrets or bank details. Retention/delete/backup policy agreed at M0; no real data without it. Incident response: isolate, revoke credentials, preserve logs, notify designated owner, assess scope, restore after approval.
