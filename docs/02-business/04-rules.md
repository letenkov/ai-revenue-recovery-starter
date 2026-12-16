# Финансовые правила BR

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| ID | Правило |
|---|---|
| BR-01 | Ключ: tenant + contract_id + period (YYYY-MM) + rule_code; валюта RUB; период [начало месяца, начало следующего). |
| BR-02 | Тариф должен быть APPROVED, действовать весь период; ровно одна версия; иначе BLOCKED. |
| BR-03 | Coverage service/invoice complete, as_of >= billing_due_date, исключения NONE, scope подтверждён. Иначе BLOCKED. |
| BR-04 | Суммировать quantity только событий ACCEPTED; CANCELLED исключить, UNKNOWN блокирует. Дубликат ID с разным содержимым блокирует импорт. |
| BR-05 | expected = base_fee + max(0, quantity - included_qty) * overage_price; округлить HALF_UP до 2 знаков. |
| BR-06 | invoiced = сумма ACTIVE invoice amount без НДС за договор/период; VOID исключить; другие статусы блокируют. Отсутствие строк при полной выгрузке = 0. |
| BR-07 | gap = expected - invoiced. gap > 0 → CANDIDATE; gap = 0 → CLEAR; gap < 0 → OVERBILLED_OUT_OF_SCOPE (информация, не находка MVP). |
| BR-08 | Платежи не уменьшают gap; их отсутствие само по себе не недовыставление. Не смешивать с задолженностью. |
| BR-09 | Findings: одна сущность на ключ, immutable revisions при новых входах; тот же input hash не создаёт ревизию. При изменении входов прежнее approval не переносить. |
| BR-10 | **v0.2 от 16.12.2026 · [D10](../01-project/06-decisions.md#d10-сумма-решения-контролёра)**. Контролёр принимает решение по доказательствам текущей ревизии. Для обоих решений обязательны сумма и непустое основание. CONFIRM допускает полное и частичное подтверждение при `0 < confirmedAmount <= potential`. Для REJECT обязательна явная сумма `"0.00"`. Учёт поступлений возможен только после подтверждения. Каждая allocation уникальна, суммарно `recovered <= confirmed`. |

**Порядок:** DQ → scope → version → coverage → compute → reconcile → persist. Нельзя считать при неопределённости. Все суммы неотрицательны во входных строках. Граница даты — ISO, timezone предприятия согласовать; в fixtures даты календарные. Поддержка возвратов/credit notes требует новых правил.
