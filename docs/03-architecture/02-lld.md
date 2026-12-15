# LLD — компоненты и интерфейсы

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| Package | Responsibility | Публичный интерфейс |
|---|---|---|
| identity | TenantContext / roles | requireRole, requireTenant |
| ingestion | stage, validate, commit | ImportService.importBatch |
| documents | content hash, source spans | DocumentStore.getSpan |
| contracts | versions and approval | ContractService.approve |
| quality | coverage and mappings | QualityService.check |
| reconciliation | pure calculation | ReconciliationEngine.evaluate |
| findings | stable case and revisions | FindingService.upsertRevision |
| investigation | agent orchestration | InvestigationService.run |
| recovery | human decisions and ledger | RecoveryService.record |
| audit | append-only events | AuditService.append |

Транзакции: staging вне бизнес-транзакции; commit batch и audit атомарно; расчёт читает immutable snapshot; upsert по уникальному ключу и input_hash; review использует version optimistic lock. Job lease, heartbeat, timeout, retry с backoff, dead-letter status; повтор безопасен. LLM не вызывать внутри транзакции. Запись evidence и revision атомарна. Ошибки: VALIDATION_ERROR, DATA_INCOMPLETE, CONFLICT, FORBIDDEN, PROVIDER_UNAVAILABLE. Use cases тестируются без Spring; адаптеры через интеграционные тесты.
