# M1 • Отчёт от 15.12.2026

**Статус — частичная реализация.** Java-контур проверен на синтетике. Gate M1 остаётся открытым до интеграционного прогона PostgreSQL и проверки идемпотентности хранилища. Подтверждения M0 отсутствуют.

## Что изменено

| Backlog | Файлы | Результат |
|---|---|---|
| RA-01 | backend/pom.xml, mvnw, .mvn/wrapper/maven-wrapper.properties, src/main/resources/application.properties, Application.java | Скелет Spring Boot, пакетные команды, профили сборки |
| RA-02 | Identity.java, RecoveryService.java | Доверенный локальный контекст, проверка ролей, tenant в запросах и составных FK |
| RA-03 | Csv.java, Snapshot.java, RecoveryService.java, db/migration/V1__core.sql | Синхронный импорт, неизменяемые снимки, SHA-256, дедупликация, журнал ошибок |
| RA-04 | Evidence.java, RecoveryService.java | Чтение документа, проверка цитаты, актор, время и основание подтверждения |
| RA-05, RA-06 | Snapshot.java, ReconciliationEngine.java | DQ и BR-01…08, расчёт BigDecimal, без LLM |
| RA-07 | Evidence.java, RecoveryService.java, V1 | BR-09, история исходов, ключ дела, ссылки на источники |
| Проверка | backend/src/test/java/recovery/{CoreTest,PostgresTest}.java | Тесты T01–08, T14 с ограничениями ниже |
| Документация | README.md, backend/README.md, 01-project/10-mvp-plan.md, 03-architecture/06-adr.md, 07-quality/02-traceability.md, 07-quality/04-m1-report.md | План, ADR-010, запуск и отчёт |

Java-классы приложения находятся в backend/src/main/java/recovery, ресурсы в backend/src/main/resources. Исходные BR, API-контракт, fixtures и независимый скрипт сохранены.

## Фактические проверки

Из корня выполнена независимая проверка Python. Для Java использовался установленный JDK 17, Maven 3.9.9 и кэш зависимостей.

```sh
python3 scripts/verify_fixtures.py
cd backend
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
./mvnw -o -Pcore -Djava.version=17 -Dmaven-clean-plugin.version=3.2.0 clean verify
RR_TENANT=DEMO RR_ACTOR=demo RR_ROLE=ADMIN "$JAVA_HOME/bin/java" -jar target/revenue-recovery-0.1.0.jar validate ../fixtures
```

- Python подтвердил 8 примеров и контрольные суммы. Все 23 теста CoreTest прошли. Проверены все поля expected.csv, границы версий, отказы coverage, статусы, округление, дубли, ссылки, цитаты, хеши и запрет роли. CLI подтвердил 8 договоров, 9 событий и 8 счетов. Чужой tenant отклонён с кодом выхода 2, чужая роль с кодом 1.
- Результаты для ноября 2026 при подтверждённых условиях совпали с эталоном. C-A и C-E дали 117 500,00 и 150 000,00 ₽ потенциального расхождения. C-B, C-D, C-G — CLEAR. C-C заблокирован из-за неполного охвата, C-H из-за неполного срока договора. C-F дал −25 000,00 ₽ вне области поиска. Финансового подтверждения или возврата средств нет.
- **Пропущен один PostgresTest**. В окружении нет JDK 21, JDBC/Flyway в кэше и Docker. Обычный ./mvnw verify не смог писать в ~/.m2, повтор с локальным каталогом сборки не смог разрешить repo.maven.apache.org. Локальный initdb PostgreSQL 14.25 завершился ошибкой shmget Operation not permitted. Миграция, фактическое сохранение, rollback, повторы, смена ревизии и изоляция в БД не проверены. Загрузка Maven с нуля также не проверена.

## Допущения и следующий шаг

1. Запустить [интеграционную проверку](../../backend/README.md) на JDK 21 с одноразовой PostgreSQL. Проверить конкурирующие запуски, аудит, права БД и review кода. Затем включить полный прогон в CI. Каталог поставлен без .git.
2. Для синтетики используем календарный месяц, attested_by из coverage, общий cutoff manifest и правила D02/D03/D09. Итоги и количество строк источника в manifest v0.1 отсутствуют. Для реальных данных нужны подтверждение владельца и согласованный контроль полноты. Для M1 файлы ограничены по размеру и размещаются в памяти. Потоковый импорт и NFR ещё не проверены.
3. До M2 завершить RA-02/04, безопасную загрузку и хранение PDF/DOCX, Spring Security, асинхронные jobs с повтором и таймаутами. В M2 реализовать OpenAPI, UI, review и BR-10 по RA-08. Финансовый контур и UAT без AI должны пройти до RA-09. Не подключались модели и внешние финансовые системы.
