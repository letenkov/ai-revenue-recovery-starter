# Задание AI-агенту разработки

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Ты — lead engineer. Построй MVP AI Revenue Recovery из текущего репозитория. Спецификация в README, AGENTS, BR, API и fixtures. Не переписывай их без согласования. Сначала составь краткий план, сопоставь задачи RA-01…14, проверь совместимость актуальных стабильных Java/Spring Boot/Spring AI версий и зафиксируй ADR. Не используй внешнюю модель в тестах по умолчанию.

**Итерация 1 (M1):** создать backend (Maven wrapper), PostgreSQL/Flyway, tenant security, import job, immutable snapshots, contract term approval, coverage validation, чистый rule engine, stable finding/revision, evidence. Unit/integration tests; все ожидаемые исходы fixtures воспроизводятся.

**Итерация 2 (M2):** API contract, React UI, RBAC, approval/rejection optimistic lock, recovery ledger, dashboard, export and audit. Security tests incl. tenant isolation and concurrent allocations. Compose local environment, migration docs.

**Итерация 3 (M3):** Spring AI adapter with mock, extraction schema, source verification, human approval, read-only tools, bounded loop, evaluation runner. No AI financial calculations. Fail closed, manual fallback. Implement model version and costs logging without sensitive content.

**Итерация 4 (M4):** CI, build, SBOM, NFR benchmark, backup restore, demo/UAT, release notes. Do not deploy or push without instruction.

Deliverable per iteration: list files changed, tested commands and actual outcomes, implemented requirements, risks/open questions, next steps. Stop and request decision for material rule ambiguities, external paid model, production access, licensing. If running in coding agent, implement iteratively rather than generating all code at once. Do not claim completion until tests and documentation exist.
