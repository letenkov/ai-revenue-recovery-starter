# Реестр рисков и ответственность

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| Риск | Вероятность/влияние | Мера | Владелец |
|---|---|---|---|
| Нет точного сопоставления ID | H/H | mapping, quarantine | Data owner |
| Неактуальная версия договора | H/H | effective dates, ручное подтверждение | CFO |
| Неполные выгрузки | H/H | coverage, BLOCKED | Data owner |
| Ложное начисление | M/H | review, golden set | CFO |
| Утечка в LLM | M/H | local/mock, DLP, approval | Security |
| Prompt injection | M/H | allowlist, isolation | AI lead |
| Не окупается | M/H | платный discovery, baseline | Sponsor |
| Переусложнение | H/M | modular monolith | Tech lead |

Sponsor утверждает бюджет; CFO утверждает правила и findings; data owner подтверждает выгрузки; tech lead отвечает за архитектуру; security утверждает обработку данных. На пилоте роли могут совмещаться, но автор AI-предложения не заменяет финансовое согласование.
