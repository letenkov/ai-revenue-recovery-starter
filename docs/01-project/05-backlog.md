# Приоритетный backlog

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| ID | Приоритет | Задача | Зависит от | Приёмка |
|---|---|---|---|---|
| RA-01 | P0 | Репозиторий, CI, версии | — | clean build, тесты |
| RA-02 | P0 | Tenant/RBAC | 01 | cross-tenant отказ |
| RA-03 | P0 | Миграции и импорт CSV | 01,02 | batch hash, отчёт ошибок |
| RA-04 | P0 | Документы и ручная валидация условий | 03 | source span, approver |
| RA-05 | P0 | DQ и coverage | 03,04 | блокировка неполных данных |
| RA-06 | P0 | Rule engine | 05 | golden set точен |
| RA-07 | P0 | Findings/evidence | 06 | один finding на ключ, история |
| RA-08 | P0 | Review UI и аудит | 07 | approve/reject с основанием |
| RA-09 | P1 | AI extraction | 04 | schema validation, human approval |
| RA-10 | P1 | Investigation tools и loop | 07,09 | лимиты, evidence refs, read-only |
| RA-11 | P1 | Evals и adversarial tests | 09,10 | quality gates |
| RA-12 | P0 | Backup, restore, runbook | 03,08 | восстановление проверено |
| RA-13 | P1 | Пилотный отчёт и UAT | 08,11,12 | go/no-go |
| RA-14 | P2 | RAG и коннекторы | 13 | новый ADR, нагрузочный baseline |
