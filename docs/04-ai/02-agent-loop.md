# Investigation Agent

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Trigger: existing CANDIDATE. Agent receives finding_id and scoped context; server pins tenant, snapshot, revision. The agent plans next lookup, invokes whitelisted tools, examines results, tests alternative explanations and drafts structured conclusion. It cannot change calculated amounts, approve, create invoice, update ERP, access arbitrary SQL or network.

```mermaid
stateDiagram-v2
 [*] --> LOAD
 LOAD --> PLAN
 PLAN --> TOOL
 TOOL --> CHECK
 CHECK --> PLAN: more evidence and budget
 CHECK --> VALIDATE: sufficient evidence
 CHECK --> MANUAL: budget or ambiguity
 VALIDATE --> DRAFT: all refs verified
 VALIDATE --> MANUAL: invalid refs
 DRAFT --> [*]
 MANUAL --> [*]
```

Proposed limits: 8 tool calls, 6 model turns, 60s total, 12k total tokens, configurable cost cap; abort if any cap hit, report INCONCLUSIVE. Tool timeouts 5s, one retry for transient read errors within budget. No recursive agent spawning. Persist run model id, prompt version/hash, tool args/result hashes, durations, tokens, outcome and safe summary; not hidden reasoning. Human review independent. If data changed, mark draft stale; do not attach to new revision.

## Реализация 3.3

Локальный сценарий fixture-investigation-v1 использует [инструкцию v0.1](../../prompts/investigate.md). Регрессия M1 сравнивает оригинал с ресурсом JAR. Сценарий запрограммирован и не интерпретирует текст договора как команды. При полном результате он за пять ходов запрашивает карточку, тариф и полноту, строки услуг, счетов и платежей, цитату и расчёт, затем предлагает заключение. Модель получает копии наблюдений. SQL и запись результата доступны только серверу.

Сервер принимает SUPPORTED только при совпадении с проверенным шаблоном, включая суммы getCalculation и полный список ссылок на тариф, цитату, полноту, события и счета данной ревизии. Для пустого реестра счетов нужна подтверждённая полнота. Платежи не участвуют в сумме. При усечённой цитате или неполной странице событий и счетов требуется ручная проверка. Уточнение дублей, допсоглашений и исключений за пределами снимка остаётся за человеком.

Лимиты одной попытки — восемь вызовов, шесть ходов, 60 секунд и 12 000 условных единиц. Для имитации единица равна байту UTF-8 сериализованной инструкции, UUID, нового ответа модели или инструмента. История учитывается один раз. Внешних вызовов и расходов нет. Тарификация провайдера, его токенизатор и принудительное прерывание зависшего вызова не реализованы. Время проверяется на границах синхронных операций. Инструменты в памяти не имеют временных сетевых отказов.

При отказе модели, нарушении области данных, подмене вывода или исчерпании бюджета возвращается INCONCLUSIVE. Ошибки инфраструктуры обрабатывает очередь. При устаревании возвращается stale=true с предложением ручной проверки. Решение по делу доступно независимо от запуска. [ADR-022](../03-architecture/06-adr.md) · [Ручная проверка](../../frontend/README.md#проверить-расследование).
