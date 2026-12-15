# Логическая модель данных и provenance

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


```mermaid
erDiagram
 TENANT ||--o{ CONTRACT : owns
 CONTRACT ||--o{ CONTRACT_VERSION : versions
 CONTRACT_VERSION ||--o{ CONTRACT_TERM : contains
 CONTRACT ||--o{ SERVICE_EVENT : covers
 CONTRACT ||--o{ INVOICE : bills
 INVOICE ||--o{ PAYMENT : receives
 CONTRACT ||--o{ COVERAGE : scopes
 CONTRACT ||--o{ FINDING : generates
 FINDING ||--o{ FINDING_REVISION : versions
 FINDING_REVISION ||--o{ EVIDENCE : cites
 FINDING ||--o{ RECOVERY : records
```

| Entity | Поля (дополнительно к tenant_id) |
|---|---|
| import_batch | id, kind, source, snapshot_id, sha256, status, imported_at |
| contract | id, external_id, customer_id |
| contract_version | id, contract_id, effective_from, effective_to_exclusive, document_id, hash |
| contract_term | id, version_id, base_fee, included_qty, overage_price, currency, source_span, status, approved_by, approved_at |
| service_event | snapshot_id, event_id, contract_id, period, quantity, status |
| invoice | snapshot_id, invoice_id, contract_id, period, amount, status |
| payment | snapshot_id, payment_id, invoice_id, amount, paid_at |
| coverage | snapshot_id, contract_id, period, completeness, as_of, due_date, exceptions, attested_by |
| finding | id, contract_id, period, rule_code, current_revision_id, row_version |
| finding_revision | id, finding_id, input_hash, rule_version, expected, invoiced, gap, outcome, status, confirmed_amount |
| evidence | id, revision_id, source_type, source_id, source_hash, span/row_ref, collected_at |
| recovery | id, finding_id, approved_revision_id, payment_id, allocation_amount, reason, actor, created_at |
| audit_event | id, actor, action, resource, old/new hashes, timestamp, correlation_id |

Physical design: every tenant-owned foreign key includes tenant_id; UNIQUE tenant+contract+period+rule; UNIQUE finding+input_hash. Decimal NUMERIC(19,2) for amounts; quantity integer; timestamps UTC. Immutable source snapshot IDs, no update in place. Evidence includes exact document page/paragraph or CSV line/key plus hash. Revisions track source versions, rule version, algorithm version, and inputs. Enforce allocation concurrency with transaction locking; no cross-tenant payment reference. Detailed DDL produced at M1; this is logical design, not migration.
