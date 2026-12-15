# AI Revenue Recovery — стартовый пакет

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Цель: выявлять оказанные B2B-услуги, по которым выставлено меньше, чем следует из подтверждённых договорных условий. Репозиторий содержит документацию, синтетические данные и первую реализацию пакетного backend. Интеграционный тест прошёл на PostgreSQL 17.12 и JDK 21.

## Реализация MVP

[Текущий статус и план продолжения](STATUS.md) · [Журнал изменений](CHANGELOG.md)

- [Задачи M2](docs/01-project/11-m2-plan.md) · [Локальный HTTPS API](backend/README.md#локальный-api-m2)
- [План M0–M4 и backlog RA-01…14](docs/01-project/10-mvp-plan.md)
- [Сборка, проверка снимка и запуск backend](backend/README.md)
- [Отчёт M1 и ограничения проверки](docs/07-quality/04-m1-report.md)

## Быстрый старт
1. Прочитать [AGENTS.md](AGENTS.md), [концепцию](docs/01-project/01-vision.md) и [границы MVP](docs/01-project/02-scope.md).
2. Согласовать открытые вопросы в [реестре решений](docs/01-project/06-decisions.md).
3. Изучить [правила](docs/02-business/04-rules.md), [HLD](docs/03-architecture/01-hld.md), [модель](docs/03-architecture/03-data-model.md), [контракт CSV](contracts/csv-contract.md).
4. Передать агенту [задание](agent/IMPLEMENTATION_TASK.md). Начинать с детерминированного вертикального среза, а не с LLM.
5. Проверить синтетические данные: `python3 scripts/verify_fixtures.py`. Это независимая проверка примеров, не тест реализации Java.

## Регрессия M1

Из корня проекта с Docker Compose, Python 3 и OpenSSL выполните

```sh
./scripts/test_postgres.sh
./scripts/verify_m1.sh
```

Первая команда проверяет сохранность данных при пересоздании контейнера. Вторая проверяет синтетику, собирает backend на JDK 21, запускает тесты с PostgreSQL, проверяет миграции, права аудита и повтор команд CLI. Пропущенные тесты или отсутствие отчётов CoreTest, PostgresTest, JobApiTest и ContractTextTest приводят к ошибке.

Каждый скрипт создаёт отдельный проект Compose со случайными паролями и временным томом. Локальный JDK и настроенный `.env` не требуются. Нужен доступ к образам Docker и Maven Central. Для проверки своего локального тома используйте инструкцию ниже.

## Локальный PostgreSQL

Из корня проекта с запущенным Docker и Compose v2 или новее. Только для синтетики.
При первом запуске создайте локальный `.env` со случайными паролями. Команда сохраняет существующий файл.

```sh
if [ ! -e .env ]; then
  (umask 077 && sed -e "s/^DB_PASSWORD=$/DB_PASSWORD=$(openssl rand -hex 24)/" \
    -e "s/^MIGRATOR_PASSWORD=$/MIGRATOR_PASSWORD=$(openssl rand -hex 24)/" \
    -e "s/^POSTGRES_PASSWORD=$/POSTGRES_PASSWORD=$(openssl rand -hex 24)/" .env.example > .env)
fi
if ! grep -q '^MIGRATOR_PASSWORD=' .env; then
  printf '\nMIGRATOR_PASSWORD=%s\n' "$(openssl rand -hex 24)" >> .env
fi
docker compose up -d --build --wait
docker compose ps
```

Для существующего `.env` задайте разные непустые `POSTGRES_PASSWORD` (администратор), `MIGRATOR_PASSWORD` (Flyway) и `DB_PASSWORD` (приложение).
PostgreSQL 17 доступен на `127.0.0.1:5432`. При занятом порте измените `DB_PORT` в `.env`.
На пустом томе владельцем баз `revenue_recovery` и `recovery_test` становится `rr_migrator`. Приложение подключается под `DB_USER` (по умолчанию `app`) с правами группы `rr_runtime`.

**Для старого тома V1** после пересоздания контейнера и до запуска Maven выполните [переход на раздельные роли](backend/README.md#переход-с-локальной-v1). Для нового тома этот шаг пропустите.

**Для базы V2 или V3** перед запуском API примените миграции до V4 командой `migrate` из примера ниже.

Для [backend](backend/README.md) в текущем терминале загрузите созданный выше файл и задайте JDBC URL.

```sh
. ./.env
export DB_USER DB_PASSWORD
export DB_URL="jdbc:postgresql://${DB_HOST}:${DB_PORT}/${DB_NAME}"
export RR_TEST_DB_URL="jdbc:postgresql://${DB_HOST}:${DB_PORT}/recovery_test"
(cd backend && SPRING_FLYWAY_USER=rr_migrator SPRING_FLYWAY_PASSWORD="$MIGRATOR_PASSWORD" ./mvnw clean verify)
DB_USER=rr_migrator DB_PASSWORD="$MIGRATOR_PASSWORD" java -jar backend/target/revenue-recovery-0.1.0.jar migrate
```

`docker compose down` останавливает сервис и сохраняет том `pgdata`. Изменение паролей или имён в `.env` не переинициализирует существующий том.
Для независимой проверки выполните `./scripts/test_postgres.sh`. Скрипт создаёт отдельный Compose-проект, проверяет обе базы и сохранность данных при пересоздании контейнера, затем удаляет свои ресурсы.

## Навигация
- `docs/01-project` — управление, объём, ценность, roadmap, backlog, риски, решения.
- `docs/02-business` — процессы, требования, правила и интервью заказчика.
- `docs/03-architecture` — архитектура, данные, интеграции, API, ADR.
- `docs/04-ai` — RAG, агент, инструменты, промпты, evals.
- `docs/05-security`, `docs/06-operations`, `docs/07-quality` — нефункциональные требования, безопасность, эксплуатация, тестирование.
- `contracts`, `fixtures`, `scripts`, `agent` — машиночитаемые спецификации, примеры и инструкция разработки.

## Статус
Все числа, договоры и клиенты в примерах синтетические. Версии библиотек и конкретные интеграции согласовываются перед реализацией. Лицензия будущего продукта не выбрана. Запрещены автоматическое выставление счетов, запись в ERP и движение средств. Документы — исходная версия, не согласованное ТЗ заказчика.
