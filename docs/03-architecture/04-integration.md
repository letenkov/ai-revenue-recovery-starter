# Интеграции и data quality

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


MVP: UTF-8 CSV upload, document upload; no external write. See contracts/csv-contract.md. One complete snapshot per source and period, manifest lists file hashes and attestation. Validate headers, encoding, duplicate keys, domain enums, dates, currency, references, range, counts, totals, schema version. Reject invalid batch atomically; report row and error code; keep quarantine metadata. Exact duplicate upload is idempotent. Conflicting snapshots are explicitly selected for run; do not silently merge.

Identity mapping: use stable contract_id from customer systems, explicit approved mapping table if IDs differ; name similarity only suggestion, never automatic financial join. Missing IDs → BLOCKED. Empty datasets need signed coverage. Data owner compares source totals, counts and cutoff with export. Payment export optional for gap, mandatory for verified recovery. Production discovery: 1С configuration, supported exports/API, CRM, Service Desk, update frequency, PII and ownership. Later connectors read-only, incremental watermark with late correction handling.
