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

## ADR-011 · Proposed · 15.12.2026 · M2.1

В локальном режиме serve-local используем Spring Security 6.5.6 из BOM Spring Boot 3.5.7 и [OpaqueTokenIntrospector](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/opaque-token.html). Проверка идёт локально по SHA-256 случайного токена. Утверждённого провайдера идентификации заказчика пока нет. Внешняя интроспекция и JWT с доверенным issuer остаются вариантами для пилота. Отзыв локального токена требует перезапуска.

Для стенда выбран HTTPS на 127.0.0.1, порт 8080 по умолчанию. В черновике OpenAPI приведён HTTP localhost. Контракт не меняли, при локальной проверке подставляется HTTPS. Токен передаётся только в Authorization. Контекст клиента и роли выводится из серверной конфигурации. Чтение заданий импорта разрешено ADMIN и AUDITOR в рамках своего tenant. Для задания импорта correlationId равен UUID задания по существующей модели аудита. До появления run jobs отдельно определить доступ к ним. До пилота согласовать матрицу прав, провайдера, сроки и отзыв токенов.

## ADR-012 · Proposed · 15.12.2026 · Асинхронные задания M2.2

Один обработчик на процесс serve-local опрашивает PostgreSQL для клиентов из конфигурации сервера. Продолжение работы после перезапуска требует присутствия клиента в конфигурации. Отдельный брокер пока не нужен. При росте очереди измерить нагрузку и пересмотреть хранение архивов и параллелизм.

- V3 хранит запрос и статус в api_job. Уникальность определяется tenant, операцией и SHA-256 ключа. Хеш тела для импорта вычисляется по ZIP, для расчёта по сериализации period и snapshotId в фиксированном порядке. Новый ключ означает новое задание. Повторный импорт того же снимка сохраняет исходную запись import_job.
- ADMIN отправляет и читает импорты, ANALYST отправляет и читает расчёты, AUDITOR читает оба вида. Решение локальное до согласования матрицы прав. Запрос от имени принятого пользователя выполняется с ролью операции. Условия берутся на момент выполнения расчёта.
- Обработчик захватывает строку через FOR UPDATE SKIP LOCKED и фиксирует RUNNING. Срок владения 30 секунд, продление каждые 10 секунд, предел 10 минут на попытку. Лимиты SQL внутри обработки — 60 секунд на оператор и 10 секунд на ожидание блокировки. Истечение срока исключает публикацию результата. Уже начатый код может завершить работу позже.
- Номер попытки и срок владения проверяются при фиксации результата в той же транзакции. Просроченный исполнитель откатывает изменения. Временные сбои возвращают задание в PENDING с задержками 2 и 4 секунды. После трёх попыток или ошибки данных задание переходит в FAILED. Содержимое запроса удаляется при терминальном переходе. Физическая очистка WAL и резервных копий в этот механизм не входит.
- Job в OpenAPI не разрешает дополнительных полей. Код ошибки остаётся в БД и журнале по correlationId, который равен UUID задания. Расширение внешней схемы требует согласования.

## ADR-013 · Proposed · 15.12.2026 · Документы и подтверждение M2.3

На синтетическом стенде ADMIN регистрирует документы в существующем снимке. Ключ версии — tenant, snapshot_id, contract_id и version_id. V4 сохраняет неизменяемые сегменты document_text вместе с оригиналом в source_file в одной транзакции. При чтении проверяются исходные хеши, при расчёте повторно проверяется точная цитата. Сохранённый текст позволяет воспроизвести результат после смены парсера. PDF разбирается [Apache PDFBox 3.0.8](https://pdfbox.apache.org/download.html), DOCX — ограниченным ZIP и StAX из JDK без DTD и внешних сущностей. Инструкции внутри документов не исполняются.

OpenAPI определяет только подтверждение, без запроса создания или редактирования условий. До согласования API выбора цитаты CONTROLLER использует локальные inspect и draft. UUID termId указывает на неизменяемый черновик с цитатой конкретного сотрудника. Версия 0 допускает один переход к APPROVED. Конкурирующие черновики для одной версии договора защищены общим первичным ключом term_approval, включая старую CLI-команду approve. В аудите TERM_DRAFT и TERM_APPROVED связаны через UUID черновика. Изменение цитаты требует нового черновика до подтверждения. Правила BR, CSV и OpenAPI сохранены.

До интерфейса согласовать создание и просмотр черновиков по сети, хранение и срок жизни. До пилота пересмотреть ADR-003 и ADR-010, изоляцию парсинга и лимиты CPU и памяти. Ограничения на размер текста не ограничивают все внутренние затраты PDFBox.
