# AI Revenue Recovery • M1

Локальный пакетный backend для синтетики. Команды выполняются в backend. Maven 3.9.9, JDK 21, Spring Boot 3.5.7, Flyway 11.7.2 и PostgreSQL JDBC 42.7.8. Скрипт mvnw использует локальный Maven нужной версии или загружает архив с проверкой SHA-512. Для загрузки нужны curl, unzip и shasum. JAVA_HOME и java в PATH должны указывать на один JDK.

## Проверка без базы

```sh
./mvnw -Pcore clean verify
RR_TENANT=DEMO RR_ACTOR=demo-admin RR_ROLE=ADMIN \
  java -jar target/revenue-recovery-0.1.0.jar validate ../fixtures
```

Профиль core отключает JDBC и Flyway. validate проверяет manifest и структуру данных, печатает SHA-256 и количество договоров, событий и счетов. Проверки допустимости начисления выполняются при run. Для проверки на JDK 17 с имеющимся кэшем см. [отчёт](../docs/07-quality/04-m1-report.md).

## PostgreSQL и миграция

Используйте только локальную синтетику. Подготовьте [Compose и переменные окружения](../README.md#локальный-postgresql). Не экспортируйте пароли администратора и мигратора в окружение обычных команд. Из backend выполните

```sh
SPRING_FLYWAY_USER=rr_migrator SPRING_FLYWAY_PASSWORD="$MIGRATOR_PASSWORD" ./mvnw clean verify
DB_USER=rr_migrator DB_PASSWORD="$MIGRATOR_PASSWORD" java -jar target/revenue-recovery-0.1.0.jar migrate
```

Первая команда применяет миграции к отдельной `RR_TEST_DB_URL` и выполняет PostgresTest под `DB_USER`. Проверяйте отсутствие пропусков в Surefire. Без RR_TEST_DB_URL интеграционные тесты пропускаются. Тесты оставляют синтетические записи с уникальными tenant. Для точечного запуска тестов также передавайте обе переменные SPRING_FLYWAY через префикс команды.

Вторая команда применяет миграции к `DB_URL` отдельным процессом. Для неё требуется сборка без профиля core. Запускайте её перед первым импортом и при появлении новых миграций. Рабочие команды отключают Flyway и проверяют членство в rr_runtime, отсутствие членства в rr_migrator и отсутствие права TRUNCATE на audit_event. Для проверки запустите из корня

```sh
docker compose exec -T postgres sh -ec 'PGPASSWORD="$DB_PASSWORD" psql -X -h 127.0.0.1 -U "$DB_USER" -d "$DB_NAME"' < scripts/check_audit_permissions.sql
```

### Переход с локальной V1

Скрипт `./scripts/upgrade_local_roles.sh` предназначен только для исходного локального Compose с двумя базами под владельцем DB_USER. Поддерживаются V1 и ещё пустая база. На новом томе не запускайте скрипт.

1. Остановите процессы backend. Сделайте и проверьте резервные копии обеих баз и ролей. Сохраните прежние DB_NAME, DB_USER и пароли. Добавьте отдельный MIGRATOR_PASSWORD в .env по инструкции в корне.
2. Из корня выполните `docker compose up -d --build --wait`, затем один раз `./scripts/upgrade_local_roles.sh`. Скрипт проверяет владельцев, создаёт роли, передаёт обе базы и объекты V1 мигратору. Каждая база обновляется в отдельной транзакции. При частичном сбое восстановите копии на отдельном томе перед повтором.
3. Выполните сборку и migrate по инструкции выше. Убедитесь в успешном применении V2, проверьте права и сохранность записей. V1 не редактируйте. Для отката используйте проверенные копии на отдельном томе.

## Сценарий ручной сверки

Следующий пример моделирует три раздельных запуска локального процесса. Доверенный launcher задаёт RR_TENANT, RR_ACTOR и RR_ROLE. Доступ к окружению равносилен доступу администратора стенда. До серверной аутентификации не предоставляйте этот CLI внешним пользователям.

```sh
export RR_TENANT=DEMO
jar=target/revenue-recovery-0.1.0.jar
RR_ACTOR=demo-admin RR_ROLE=ADMIN java -jar "$jar" import ../fixtures
RR_ACTOR=demo-controller RR_ROLE=CONTROLLER java -jar "$jar" inspect DEMO-2026-11 C-A C-A-V1
```

Контролёр сверяет документ, даты, стоимость, лимит и ставку с импортированными условиями. Только после проверки он передаёт уникальную дословную цитату и основание. Аргументы команд видны локально, используйте только синтетику.

```sh
RR_ACTOR=demo-controller RR_ROLE=CONTROLLER java -jar "$jar" approve DEMO-2026-11 C-A C-A-V1 \
  'Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок. Каждая принятая заявка сверх лимита оплачивается по 2500.00 RUB.' \
  'Сверены версия, даты и пункт 4.3'
RR_ACTOR=demo-analyst RR_ROLE=ANALYST java -jar "$jar" run DEMO-2026-11
```

После подтверждения только C-A остальные договоры остаются BLOCKED. Для полного golden сценария PostgresTest отдельно подтверждает каждую синтетическую версию. Импорт не присваивает права из CSV. Суммы в RUB без НДС. Платежи служат контекстом. Подтверждение условий и решение по находке — разные операции, вторую планируем в M2.

## Хранение и повтор

- Импорт принимает каталог, проверяет байты из manifest.json, строгий UTF-8, формат строк, ключи, периоды, ссылки и диапазоны. Максимум 25 МБ на файл и 100 МБ на набор. Документы — непустой Markdown в contracts/. Файлы expected.csv и evals.jsonl только проверяются по хешу. CSV-ошибка содержит имя файла, код и номер логической записи с заголовком под номером 1. Номер 0 означает ошибку уровня файла или пакета.
- Одна транзакция фиксирует snapshot, исходные файлы, результат задания и аудит. После отказа сохраняется только метаинформация об ошибке и аудит. Повтор того же manifest возвращает исходный UUID. Изменение байтов при том же snapshot_id требует нового идентификатора.
- Условия привязаны к снимку. Цитата хранится со смещением в UTF-16 от нуля. Перед расчётом повторно проверяются хеши и цитаты. Входной хеш включает manifest, договор, правило, алгоритм и подтверждения. Снимок хранит точные CSV, при чтении они снова разбираются. Доказательства в calculation.evidence содержат ссылки на записи, цитаты и хеши.
- Расчёты одного tenant и месяца сериализуются транзакционной блокировкой. Расчёт с новым хешем создаёт ревизию. Первый положительный gap открывает finding. Активны только дела, у которых текущая ревизия CANDIDATE. Повтор прежнего хеша возвращает результат запрошенного снимка и не меняет указатель на текущую ревизию.

## Локальный API M2

Запуск из backend после сборки и migrate с переменными DB_URL, DB_USER и DB_PASSWORD. Нужны JDK 21 с keytool, OpenSSL, shasum и curl. Только для синтетики. Команды создают временный сертификат и случайный токен для чтения задания импорта в DEMO. Запустите в одном терминале.

```sh
jar=target/revenue-recovery-0.1.0.jar
job=$(RR_TENANT=DEMO RR_ACTOR=demo-admin RR_ROLE=ADMIN java -jar "$jar" import ../fixtures | grep -E '^[0-9a-f-]{36}$')
tls_dir=$(mktemp -d)
export SERVER_SSL_KEY_STORE="file:$tls_dir/local.p12"
export SERVER_SSL_KEY_STORE_PASSWORD=$(openssl rand -hex 24)
keytool -genkeypair -alias local -keystore "$tls_dir/local.p12" -storetype PKCS12 \
  -storepass:env SERVER_SSL_KEY_STORE_PASSWORD -keyalg RSA -dname CN=localhost \
  -ext SAN=ip:127.0.0.1 -validity 1
keytool -exportcert -alias local -keystore "$tls_dir/local.p12" \
  -storepass:env SERVER_SSL_KEY_STORE_PASSWORD -rfc -file "$tls_dir/local.pem"
token=$(openssl rand -hex 32)
digest=$(printf %s "$token" | shasum -a 256 | cut -d' ' -f1)
export RR_API_IDENTITIES="[{\"tenant\":\"DEMO\",\"actor\":\"local-admin\",\"role\":\"ADMIN\",\"sha256\":\"$digest\"}]"
java -jar "$jar" serve-local &
api_pid=$!
```

После запуска сервера проверьте ответ. При успешном импорте получите id задания, статус SUCCEEDED и correlationId.

```sh
printf 'Authorization: Bearer %s\n' "$token" | curl -fsS --cacert "$tls_dir/local.pem" \
  -H @- "https://127.0.0.1:8080/api/v1/jobs/$job"
kill "$api_pid"
unset token digest RR_API_IDENTITIES SERVER_SSL_KEY_STORE SERVER_SSL_KEY_STORE_PASSWORD
```

После остановки удалите временные файлы сертификата из каталога `$tls_dir`. Не сохраняйте токены в репозитории. Массив RR_API_IDENTITIES задаёт соответствие SHA-256 токена, клиента, сотрудника и роли. Пустой список, неизвестная роль и повторный хеш запрещены. Для отзыва токена удалите запись и перезапустите процесс. Автоматического истечения срока у локальных токенов нет.

Доступ к GET /api/v1/jobs/{jobId} разрешён ADMIN и AUDITOR своего клиента. Для других ролей ответ 403, без действующего Bearer 401, для неизвестного или чужого задания 404. Успешное чтение добавляет JOB_READ в audit_event. Для обычных команд CLI веб-сервер не запускается.
