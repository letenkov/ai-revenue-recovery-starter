# Traceability matrix

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| FR | Backlog | Tests |
|---|---|---|
| 01 | RA-03 | T01/T02 |
| 02/03 | RA-04/09 | T03/T04/T09 |
| 04/05 | RA-05/06 | T05/T06/T07 |
| 06 | RA-07 | T02/T08 |
| 07 | RA-10/11 | T09/T10 |
| 08 | RA-08 | T11 |
| 09 | RA-08 | T12 |
| 10/12 | RA-08 | T13 |
| 11 | RA-02/08 | T14 |

T01 import invalid row atomic; T02 same snapshot rerun; T03 version coverage; T04 approve required; T05 incomplete coverage; T06 correct gap vs golden; T07 invoice/payment distinctions and excluded statuses; T08 evidence hash and revision; T09 ambiguous/injection extraction; T10 scoped tool and cap; T11 unauthorized/stale review; T12 duplicate/over-cap recovery; T13 separate metrics and evidence export; T14 cross-tenant read/write denied. NFR load and restore separately. Expected states in fixtures/expected.csv; see [M1 execution report](04-m1-report.md) for the completed M1 regression and remaining scope.

See the [M2 acceptance report](05-m2-report.md) for T11–14, concurrent allocations, the browser workflow and a same-cluster restore check. See the [M3 evaluation report](06-m3-report.md) for T09–10, source validation, abstention and mock investigation results.

## RA-13 · Приёмка

| Шаги [UAT](03-uat.md) | Критерии | Подтверждение |
|---|---|---|
| U01–U03 | T01–T08 | Импорт, утверждение тарифа, воспроизводимый расчёт C-A |
| U04, U10 | T09, T10 | Источники и отказ имитации, сохранение ручного пути |
| U05–U09 | T11–T14 | Проверка решения, поступлений, разделения ролей и экспорта |
| U11 | RA-12 | Восстановление на отдельном экземпляре и сверка доказательств |

[Инженерный отчёт](08-pilot-report.md) и [протокол участников](09-uat-record.md) фиксируют разные этапы приёмки.
