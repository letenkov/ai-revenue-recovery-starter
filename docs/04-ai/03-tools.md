# Tool catalogue and authorization

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| Tool | Args (tenant implicit) | Returns |
|---|---|---|
| getFinding | findingId | pinned revision, deterministic amounts |
| getContractTerms | contractId, period | approved term + span, version |
| getCoverage | contractId, period | completeness, cutoff, exceptions |
| listServiceEvents | contractId, period, cursor | accepted/cancelled, aggregate, refs |
| listInvoices | contractId, period, cursor | status, amounts, refs |
| listPayments | contractId, period, cursor | optional settlement context |
| getEvidence | evidenceId | scoped excerpt/ref |
| getCalculation | findingId | rule_version, input_hash, operands |

Server ignores supplied tenant and rejects IDs outside pinned case. Cursor and max 100 rows; return aggregates and bounded excerpts. No createFinding tool: backend creates candidate from rules; draft is persisted by trusted orchestrator after validation. Tool errors typed, no raw stack traces. Allowed purposes: rule verification and evidence assembly. Schema and contract tests enforce bounded arguments. Provider tool output remains untrusted data for subsequent model context.

## Реализация 3.2 · T10

Вход в набор операций доступен ANALYST. Сервер сопоставляет UUID дела и текущей ревизии со своим клиентом и проверяет статус CANDIDATE. Клиент, снимок и ревизия не задаются моделью. Аргументы передаются как один JSON-объект. Лишние поля, в том числе tenant, отклоняются. Повторные ключи и данные после JSON запрещены. Идентификаторы сравниваются целиком.

| Операция | Что проверить в ответе |
|---|---|
| getFinding | Дело, текущая на момент открытия ревизия, снимок, договор, месяц, причина и исходная разница |
| getContractTerms | Действующая версия, ссылка на строку тарифа и цитата утверждённого условия. Статус из CSV не используется как разрешение |
| getCoverage | Строка coverage.csv с признаками полноты, сроком и исключениями |
| listServiceEvents | Строки событий со статусами и общий acceptedQuantity из расчёта |
| listInvoices | Строки счетов со статусами и общая сумма invoiced из расчёта |
| listPayments | Поступления по счетам этого дела в исходном снимке. provided=false означает отсутствие файла. Это контекст для проверки, не результат взыскания |
| getEvidence | Фрагмент по точному evidenceId текущей ревизии, источник, SHA-256, положение и признак усечения |
| getCalculation | Код и версия правила, хеш входа, формула, операнды и исходные суммы |

Для первой страницы опустите cursor или передайте null. В следующем вызове того же инструмента передайте nextCursor. Значение null в ответе означает конец списка. Курсор действует только внутри одного запуска. В списках totalRows и агрегаты относятся ко всему делу в снимке. Поля отдельных строк CSV передаются строками. Суммы нормализованы до двух десятичных знаков.

Успех содержит data и error=null. При отказе data=null. DENIED означает неизвестную операцию или недопустимую область данных. INVALID_ARGUMENTS означает ошибку формата, INVALID_CURSOR — неизвестную страницу. CALL_LIMIT, TIME_LIMIT и RESULT_LIMIT означают исчерпание бюджета. Данные и цитаты инструментов остаются недоверенным вводом.

На один запуск допускается восемь попыток, включая отказы. Лимит времени сессии 60 секунд, отдельного синхронного вызова 5 секунд. На вход допускается 4 КиБ JSON, на ответ 64 КиБ, на страницу 100 строк. Фрагмент содержит до 512 единиц UTF-16. Идентификаторы и отдельные поля строк длиннее 512 единиц не поддерживаются на этом стенде. Проверки времени до и после обработки отбрасывают просроченный результат. Принудительного прерывания потока нет.

[Ручная проверка CLI](../../backend/README.md#инструменты-расследования) · [Решение ADR-021](../03-architecture/06-adr.md)
