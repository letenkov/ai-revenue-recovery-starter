# Non-functional requirements

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Proposed targets for synthetic baseline: 100k service rows, 10k invoices, 1k contracts per run; 2 concurrent jobs, 10 UI users; run <= 10 min excluding AI; bounded list p95 <= 1s on reference host (4 vCPU/16 GB), measure rather than assume. Import streaming, file size cap 25 MB per file, batch splitting if needed; no full source tables sent to LLM. Job and API timeouts, max retries, circuit breaker. RPO 24h / RTO 4h proposed for pilot, validate restore. Availability during agreed business hours, no formal SLA before discovery. Accessibility: keyboard navigation and readable statuses, no colour-only semantics. Currency and timestamps deterministic; errors fail closed. Capacity and retention depend on customer.
