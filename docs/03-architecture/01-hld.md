# HLD — системная архитектура

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Модульный монолит с PostgreSQL и отдельным хранилищем документов. Backend владеет бизнес-правилами и контролем доступа. LLM — заменяемый внешний или локальный компонент, не источник истины.

```mermaid
flowchart LR
 SRC[CSV / PDF / DOCX] --> ING[Import and DQ]
 ING --> DB[(PostgreSQL)]
 ING --> OBJ[(Object storage)]
 OBJ --> EXT[Contract extraction]
 EXT --> LLM[LLM adapter]
 EXT --> REVIEW[Human review]
 REVIEW --> DB
 DB --> RULE[Rule engine]
 RULE --> CASE[Case module]
 CASE --> AGENT[Investigation orchestrator]
 AGENT --> TOOLS[Scoped read tools]
 TOOLS --> DB
 AGENT --> LLM
 CASE --> UI[React UI]
 UI --> REVIEW
 CASE --> AUDIT[Audit]
```

Trust boundaries: browser → authenticated API; backend → DB/object store; isolated LLM adapter → approved endpoint. LLM получает только scoped redacted snippets и structured results. Контролёр утверждает условия и финансовый вывод через API. Импорт и расчёт запускаются асинхронно; UI опрашивает job. Отказ LLM не препятствует ручной проверке и P0.
