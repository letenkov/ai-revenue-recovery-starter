# M1 • Отчёт от 15.12.2026

**Статус — частичная реализация.** Интеграционная проверка PostgreSQL пройдена. Подтверждения M0 отсутствуют.

## Задача 1.4.1 · Разделение ролей · 15.12.2026

**Избыточные права приложения устранены для проверенной конфигурации Compose.** PostgreSQL 17.12, Maven 3.9.9, JDK 21.0.7. Команды для воспроизведения приведены в [README](../../README.md#локальный-postgresql) и [инструкции миграции](../../backend/README.md#postgresql-и-миграция).

- Владелец баз и объектов Flyway — rr_migrator. Команда migrate выполняется отдельно. Приложение использует группу rr_runtime без LOGIN. V2 выдаёт SELECT и INSERT на семь таблиц приложения. UPDATE ограничен current_revision и row_version в finding и столбцом id в snapshot для SELECT FOR UPDATE. Триггер V1 запрещает изменение строк snapshot. V1 не менялась.
- Проверены пустой кластер и переход с исходного Compose, где основная база содержала V1 с тестовым событием, а recovery_test была пуста. Скрипт upgrade_local_roles.sh передал владение, Flyway сохранил V1 и применил V2. Старое событие осталось в журнале. В обоих сценариях после migrate выполнен импорт через CLI под app.
- В обоих прогонах `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify` завершился успешно. Surefire подтвердил 23 CoreTest и 7 PostgresTest без пропусков. Для тестов передавались SPRING_FLYWAY_USER и SPRING_FLYWAY_PASSWORD. Проверены права роли и отказ UPDATE и DELETE с SQLSTATE 42501. Отдельно в каждой одноразовой базе проверен отказ TRUNCATE с тем же кодом в откатываемой транзакции. Проверка scripts/check_audit_permissions.sql прошла в обеих базах.
- `./scripts/test_postgres.sh` подтвердил отсутствие CREATE в public у app, создание таблиц мигратором и сохранность таблицы при пересоздании контейнера. `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши.
- Границы проверки — локальная синтетика и доверенный администратор. У app остаётся чтение журнала для проверок и добавление событий. RLS выключен, прямой SQL этой роли не изолирует клиентов. Владелец и суперпользователь сохраняют административные полномочия. Восстановление из резервной копии не проверялось.

## Задача 1.4 · Права PostgreSQL и журнал аудита · 15.12.2026

**Исходная проверка до исправления 1.4.1 не пройдена.** В локальном Compose роль app владеет базой, таблицами приложения и историей Flyway. У неё нет прав суперпользователя, но есть CREATE в public и TRUNCATE на audit_event. RLS выключен. Проверки tenant в RecoveryService не ограничивают прямой SQL под этой ролью.

- Новый тест `PostgresTest.auditRejectsRowChangesAndAcceptsNewEvents` проверяет запись IMPORT с идентификатором задания, отказ UPDATE и DELETE, сохранность исходного события и добавление INSPECT. Допустимы отказ триггера V1 (P0001 с сообщением immutable record) или запрет операции правами PostgreSQL (42501).
- Отдельно в одноразовой recovery_test при прямом подключении app проверили TRUNCATE внутри транзакции. До операции было 97 событий, после неё 0, после ROLLBACK снова 97. Триггер immutable срабатывает только для UPDATE и DELETE. Очистка таблицы не входит в автоматические проверки на пользовательской базе.
- На JDK 21.0.7 и PostgreSQL 17.12 в Docker выполнено `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify`. Прошли 23 CoreTest и 6 PostgresTest без пропусков. `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши. Отдельная проверка прав завершилась с кодом psql 3 для app.
- Во второй одноразовой БД после миграции создана отдельная роль без владения объектами. Ей предоставлены USAGE на public, SELECT и INSERT на семь таблиц приложения, UPDATE(id) на snapshot для блокировки строк и UPDATE(current_revision, row_version) на finding. С отключённым Flyway повторно прошли все 29 тестов и проверка прав. Этот эксперимент стал основой исправления 1.4.1. Права чтения аудита нужны текущим тестам, необходимость их для приложения следует оценить отдельно.

### Повторная проверка

Подготовьте [тестовую базу и переменные окружения](../../README.md#локальный-postgresql). Из корня проекта выполните команды ниже. Убедитесь, что в Surefire нет пропусков. Скрипт SQL читает системные каталоги и проверяет владельца и права записи на audit_event. Он не меняет данные и не проверяет все способы повышения привилегий.

```sh
(cd backend && SPRING_FLYWAY_USER=rr_migrator SPRING_FLYWAY_PASSWORD="$MIGRATOR_PASSWORD" ./mvnw clean verify)
docker compose exec -T postgres sh -ec 'PGPASSWORD="$DB_PASSWORD" psql -X -h 127.0.0.1 -U "$DB_USER" -d recovery_test' < scripts/check_audit_permissions.sql
```

## Задача 1.3 · RA-02 · T14 · 15.12.2026

Два теста в `PostgresTest` проверяют изоляцию клиентов на синтетических данных. У каждого клиента свой tenant в доверенном контексте запуска.

- `foreignSnapshotIsUnavailableForReadsAndWrites` проверяет отказ MANIFEST при импорте чужого пакета и NOT_FOUND при просмотре, подтверждении и расчёте чужого снимка. У владельца остался только аудит импорта. Задание FAILED и событие IMPORT_FAILED относятся к инициатору отказавшего импорта. Подтверждений и расчётов нет у обоих клиентов.
- `identicalBusinessKeysKeepTenantDataSeparate` использует одинаковые имена пользователей, идентификаторы снимка, договора и версии, период и правило. Документы и счета различаются. Чужая цитата отклонена с INVALID_SPAN. Подтверждение первого клиента не разблокировало расчёт второго. После независимых подтверждений расхождения составили 117 500,00 и 67 500,00 ₽. Проверены цитаты в доказательствах и разные текущие ревизии. PostgreSQL отклонил ссылку на ревизию другого клиента по составному внешнему ключу (SQLSTATE 23503).
- В Docker на JDK 21.0.7 и PostgreSQL 17.12 выполнено `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify`. Прошли 23 CoreTest и 5 PostgresTest без пропусков. `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши.
- Для повтора с JDK 21 подготовьте [тестовую базу и переменные окружения](../../README.md#локальный-postgresql). Из backend выполните `./mvnw -Dtest='PostgresTest#foreignSnapshotIsUnavailableForReadsAndWrites+identicalBusinessKeysKeepTenantDataSeparate' test`. Проверьте два выполненных теста без пропусков в Surefire.
- Область проверки ограничена RecoveryService и связью finding → calculation. Прямой доступ роли БД к строкам, RLS и аутентификация HTTP здесь не проверялись. Код приложения и схема БД не менялись.

## Задача 1.2 · RA-07 · BR-09 · 15.12.2026

В `PostgresTest.concurrentSnapshotsKeepBothRevisions` два синтетических снимка одного tenant за ноябрь 2026 отличаются суммой счёта C-A. Условия C-A подтверждены отдельно для каждого снимка. Третья сессия удерживает транзакционную блокировку для tenant и месяца, пока в `pg_locks` не появятся две ожидающие сессии. После освобождения блокировки тест определяет порядок публикации по ID событий RECONCILE.

- Для C-A сохранены две ревизии с расхождениями 117 500,00 и 67 500,00 ₽, разными входными хешами и ссылками на свои снимки. У единственной находки текущей осталась вторая опубликованная ревизия. Повтор первого опубликованного снимка сохранил указатель и версию строки. На восемь договоров и два снимка пришлось 16 расчётов и 16 событий CALCULATION.
- В Docker на JDK 21.0.7 и PostgreSQL 17.12 команда `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify` завершилась успешно. Прошли 23 CoreTest и 3 PostgresTest без пропусков. Новый тест дополнительно прошёл пять раз. Скрипт `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши.
- Для воспроизведения подготовьте [тестовую базу и переменные окружения](../../README.md#локальный-postgresql). Из backend выполните `./mvnw -Dtest=PostgresTest#concurrentSnapshotsKeepBothRevisions test`. Требуются три доступных соединения. В Surefire должен быть один выполненный тест без пропуска.
- Проверены два исхода CANDIDATE. Порядок захвата блокировки произвольный. Переход CANDIDATE → CLEAR проверен отдельно в последовательном сценарии. Код приложения и схема БД не менялись.

## Задача 1.1 · RA-03 · T01/T02 · 15.12.2026

В `PostgresTest.rollbackPartialImportAndRetry` проверены частичная запись, откат, журнал ошибки и повтор того же пакета. Тест использует отдельный синтетический tenant. Обёртка JDBC перехватывает подготовку INSERT в source_file. Когда в текущей транзакции видны снимок, задание SUCCEEDED и один файл, тест повторно вставляет этот файл. PostgreSQL отклоняет дубликат с SQLSTATE 23505.

- Проверены вызов rollback и состояние базы через новое подключение. Снимков и файлов нет. Остались ровно одно задание FAILED и одно событие IMPORT_FAILED с идентификатором этого задания.
- Повтор прошёл успешно. Ещё один импорт вернул тот же UUID. Сохранены один снимок, полный набор файлов, история отказа и одна пара SUCCEEDED и IMPORT.
- В Docker на JDK 21.0.7 и PostgreSQL 17.12 выполнено `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify`. Прошли 23 CoreTest и 2 PostgresTest без пропусков. `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши.
- Для воспроизведения подготовьте [тестовую базу и переменные окружения](../../README.md#локальный-postgresql). Из backend выполните `./mvnw -Dtest=PostgresTest#rollbackPartialImportAndRetry test` и проверьте в Surefire один выполненный тест без пропуска.
- Допущения — импорт пишет файлы по одному, БД доступна для регистрации отказа. Обрыв соединения и отказ при фиксации транзакции не моделировались. Изменения приложения и миграции не потребовались.

## Предыдущая проверка 15.12.2026

- `python3 scripts/verify_fixtures.py` подтвердил 8 сценариев и хеши. `docker compose config --quiet` и `./scripts/test_postgres.sh` прошли. Проверены доступ к обеим базам, отсутствие прав суперпользователя у app и сохранность таблицы после пересоздания контейнера.
- В отдельной сети Compose запущены PostgreSQL 17.12 и `maven:3.9.9-eclipse-temurin-21` (Java 21.0.7, Linux arm64). В копии backend с соседним fixtures выполнено `./mvnw -V -B -ntp -Dmaven.repo.local=/work/cache clean verify` с DB_USER, DB_PASSWORD и RR_TEST_DB_URL=jdbc:postgresql://postgres:5432/recovery_test. Сборка успешна. Surefire подтвердил 23 CoreTest и 1 PostgresTest, ошибок и пропусков нет. Для воспроизведения с JDK на хосте см. [README](../../README.md#локальный-postgresql).
- Flyway применил V1 в обеих пустых базах. PostgresTest проверил отказ для испорченного файла, повтор импорта, отказ чужому tenant при расчёте, подтверждение условий, все эталонные результаты, хеш доказательства, защиту расчётов от удаления, смену ревизии и повтор старого снимка. В аудите recovery_test зафиксированы 2 IMPORT, 2 IMPORT_FAILED, 9 TERM_APPROVED, 5 RECONCILE и 24 CALCULATION.
- В revenue_recovery выполнены validate, import и approve только для C-A по [инструкции CLI](../../backend/README.md). Последнюю команду run запустили параллельно в двух процессах. JSON совпал, C-A дал 117 500,00 ₽, остальные 7 результатов BLOCKED. SQL подтвердил один снимок, одну находку, 8 расчётов и 2 события RECONCILE. Тестовые контейнеры и тома удалены.
- Ограничения проверки — испорченный файл отклонён до записи. Откат проверен позднее в задаче 1.1. Конкуренция разных снимков проверена в задаче 1.2. Изоляция при записи через RecoveryService проверена в задаче 1.3.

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

## Первичный прогон на Java 17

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

## Допущения и оставшиеся работы

1. Провести ревью и полную регрессию. Включить полный прогон в CI.
2. Для синтетики используем календарный месяц, attested_by из coverage, общий cutoff manifest и правила D02/D03/D09. Итоги и количество строк источника в manifest v0.1 отсутствуют. Для реальных данных нужны подтверждение владельца и согласованный контроль полноты. Для M1 файлы ограничены по размеру и размещаются в памяти. Потоковый импорт и NFR ещё не проверены.
3. До M2 завершить RA-02/04, безопасную загрузку и хранение PDF/DOCX, Spring Security, асинхронные jobs с повтором и таймаутами. В M2 реализовать OpenAPI, UI, review и BR-10 по RA-08. Финансовый контур и UAT без AI должны пройти до RA-09. Не подключались модели и внешние финансовые системы.
