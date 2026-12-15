# Architecture Decision Records

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| ADR | Status | Decision / alternatives / consequence |
|---|---|---|
| ADR-001 | Proposed | Modular monolith over microservices: fewer failure modes; split only on measured need. |
| ADR-002 | Proposed | Deterministic calculations over LLM arithmetic: auditability; model cannot invent sums. |
| ADR-003 | Proposed | PostgreSQL + object storage over lakehouse: adequate for pilot; immutable snapshots. |
| ADR-004 | Proposed | Read-only agent tools over arbitrary SQL/MCP: restricted surface; more adapters. |
| ADR-005 | Proposed | Human approval over autonomous finance: lowers risk; manual workload. |
| ADR-006 | Proposed | Direct document extraction first, optional pgvector RAG only after measuring retrieval need. |
| ADR-007 | Proposed | Java/Spring AI over Python agent stack: fit to target engineering stack; verify versions. |
| ADR-008 | Proposed | CSV-first over ERP connectors: quick validation; manual export effort. |
| ADR-009 | Proposed | Local/mock LLM by default, external only approved: privacy; model quality may vary. |

Each ADR requires owner, decision date, context, alternatives, consequences and reversal trigger before promotion to Accepted. If a change impacts rules, revise contract and golden tests.

## ADR-010 • Proposed • 15.12.2026 • Tech Lead

Для M1 целевая Java 21, Maven 3.9.9, Spring Boot 3.5.7 (локальный кэш), зависимости PostgreSQL и Flyway из BOM Boot. Java 17 допустима для изолированных проверок. [Требования Boot 3.5](https://docs.spring.io/spring-boot/3.5/system-requirements.html) и [матрица Spring AI 1.0.9](https://docs.spring.io/spring-ai/reference/1.0/getting-started.html) допускают эту линию Boot. AI 1.0.9 только ориентир совместимости для M3, зависимости в M1 нет. Альтернатива для следующей проверки — Boot 4 и AI 2. Перед пилотом обязательны пересмотр поддержки и патчей, сканирование и повтор golden. Смена линии при окончании поддержки или несовместимости.

Первый адаптер — локальный пакетный процесс на синтетике. Сохраняем исходные байты в PostgreSQL вместе с хешами, чтобы атомарно фиксировать малый snapshot. При переходе на загрузки через HTTP или превышении лимитов вынести документы в отдельное хранилище по ADR-003.
