# AI Revenue Recovery • M1

Локальный пакетный backend для синтетики. Команды выполняются в backend. Maven 3.9.9, JDK 21, Spring Boot 4.2.0, Spring Framework 7.1.0, Spring Security 7.2.0, Tomcat 11.0.30, Flyway 12.11.0 и PostgreSQL JDBC 42.7.14. Скрипт mvnw использует локальный Maven нужной версии или загружает архив с проверкой SHA-512. Для загрузки нужны curl, unzip и shasum. JAVA_HOME и java в PATH должны указывать на один JDK.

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
3. Выполните сборку и migrate по инструкции выше. Убедитесь в успешном применении V2–V7, проверьте права и сохранность записей. V1 не редактируйте. Для отката используйте проверенные копии на отдельном томе.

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

После подтверждения только C-A остальные договоры остаются BLOCKED. Для полного golden сценария PostgresTest отдельно подтверждает каждую синтетическую версию. Импорт не присваивает права из CSV. Суммы в RUB без НДС. Платежи служат контекстом. Подтверждение условий и решение по находке — разные операции, вторая доступна через HTTPS.

## Хранение и повтор

- Импорт принимает каталог, проверяет байты из manifest.json, строгий UTF-8 для CSV и Markdown, формат строк, ключи, периоды, ссылки и диапазоны. Максимум 25 МБ на файл и 100 МБ на набор. Документы — непустой Markdown, текстовый PDF или DOCX в contracts/. Файлы expected.csv и evals.jsonl только проверяются по хешу. CSV-ошибка содержит имя файла, код и номер логической записи с заголовком под номером 1. Номер 0 означает ошибку уровня файла или пакета.
- Одна транзакция фиксирует snapshot, исходные файлы, результат задания и аудит. После отказа сохраняется только метаинформация об ошибке и аудит. Повтор того же manifest возвращает исходный UUID. Изменение байтов при том же snapshot_id требует нового идентификатора.
- Условия привязаны к снимку. Цитата хранится со смещением в UTF-16 от нуля. Перед расчётом повторно проверяются хеши и цитаты. Входной хеш включает manifest, договор, правило, алгоритм и подтверждения. Снимок хранит точные CSV, при чтении они снова разбираются. Доказательства в calculation.evidence содержат ссылки на записи, цитаты и хеши.
- Расчёты одного tenant и месяца сериализуются транзакционной блокировкой. Расчёт с новым хешем создаёт ревизию. Первый положительный gap открывает finding. Активны только дела, у которых текущая ревизия CANDIDATE. Повтор прежнего хеша возвращает результат запрошенного снимка и не меняет указатель на текущую ревизию.

## Локальный API M2

Запуск из backend после сборки и migrate с переменными DB_URL, DB_USER и DB_PASSWORD. Нужны JDK 21 с keytool, OpenSSL, shasum, Python 3 и curl. Для существующей базы V2–V5 перед запуском выполните migrate под rr_migrator. Только для синтетики. Команды создают временный сертификат и отдельные токены для импорта, подтверждения и расчёта в DEMO. Запустите в одном терминале.

```sh
jar=target/revenue-recovery-0.1.0.jar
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
analyst_token=$(openssl rand -hex 32)
analyst_digest=$(printf %s "$analyst_token" | shasum -a 256 | cut -d' ' -f1)
controller_token=$(openssl rand -hex 32)
controller_digest=$(printf %s "$controller_token" | shasum -a 256 | cut -d' ' -f1)
export RR_API_IDENTITIES="[{\"tenant\":\"DEMO\",\"actor\":\"local-admin\",\"role\":\"ADMIN\",\"sha256\":\"$digest\"},{\"tenant\":\"DEMO\",\"actor\":\"local-analyst\",\"role\":\"ANALYST\",\"sha256\":\"$analyst_digest\"},{\"tenant\":\"DEMO\",\"actor\":\"demo-controller\",\"role\":\"CONTROLLER\",\"sha256\":\"$controller_digest\"}]"
java -jar "$jar" serve-local &
api_pid=$!
```

После запуска сервера создайте архив из синтетических файлов manifest. При повторной отправке используйте те же байты ZIP и тот же Idempotency-Key.

```sh
python3 - "$tls_dir/demo.zip" <<'PYZIP'
import json, sys, zipfile
from pathlib import Path
root = Path("../fixtures")
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    for name in ["manifest.json", *json.loads((root / "manifest.json").read_text())["files"]]:
        z.write(root / name, name)
PYZIP
api=https://127.0.0.1:8080/api/v1
request_job() {
  bearer=$1
  shift
  printf 'Authorization: Bearer %s\n' "$bearer" | curl -fsS --cacert "$tls_dir/local.pem" -H @- "$@"
}
read_job_id() { python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])'; }
job=$(request_job "$token" -H 'Idempotency-Key: demo-upload-1' -F "snapshot=@$tls_dir/demo.zip" "$api/imports" | read_job_id)
request_job "$token" "$api/jobs/$job"
```

Повторяйте GET до SUCCEEDED или FAILED. После успешного импорта выберите один способ подтверждения. Можно выполнить inspect и approve из раздела ручной сверки или пройти следующий сценарий для ещё не подтверждённой версии. На чистом стенде выполните inspect, сверьте документ, даты и все параметры тарифа, затем выберите уникальную цитату. Последняя строка вывода draft содержит termId, expectedVersion и проверенный фрагмент.

```sh
export RR_TENANT=DEMO RR_ACTOR=demo-controller RR_ROLE=CONTROLLER
java -jar "$jar" inspect DEMO-2026-11 C-A C-A-V1
java -jar "$jar" draft DEMO-2026-11 C-A C-A-V1 \
  'Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок. Каждая принятая заявка сверх лимита оплачивается по 2500.00 RUB.'
```

После сверки подставьте полученный UUID в term_id.

```sh
term_id='UUID-из-draft'
request_job "$controller_token" -H 'Content-Type: application/json' \
  -d '{"expectedVersion":0,"reason":"Сверены даты и пункт 4.3"}' "$api/contract-terms/$term_id/approval"
```

Для проверки статуса перед отправкой или при потере ответа выполните

```sh
request_job "$controller_token" "$api/contract-terms/$term_id/approval" | python3 -m json.tool
```

PENDING означает, что версия в этом снимке ещё не утверждена. При APPROVED повторное утверждение не требуется, даже если идентификатор черновика новый. Поля document и quote относятся к запрошенному черновику. Если сверка после утверждения ещё не выполнялась, запустите её под ролью ANALYST для возвращённых snapshotId и period.

Черновик доступен тому же сотруднику в том же tenant. Для чужого черновика сервер вернёт 404, при повторном подтверждении или устаревшей версии — 409. Без подтверждений задание расчёта успешно сохранит исходы BLOCKED. После изменения подтверждений запускайте новый расчёт с новым ключом.

```sh
run=$(request_job "$analyst_token" -H 'Idempotency-Key: demo-run-1' -H 'Content-Type: application/json' \
  -d '{"period":"2026-11","snapshotId":"DEMO-2026-11"}' "$api/runs" | read_job_id)
request_job "$analyst_token" "$api/jobs/$run"
```

### Извлечение тарифа M3

Для ещё не согласованной версии вместо ручного выбора цитаты через draft доступна команда extract. Выполняйте от имени того же CONTROLLER, который проверит и утвердит предложение. Текущий mock распознаёт полный шаблон синтетических договоров за ноябрь 2026 года. На стенде после demo можно взять C-B.

```sh
export RR_TENANT=DEMO RR_ACTOR=demo-controller RR_ROLE=CONTROLLER
java -jar "$jar" inspect DEMO-2026-11 C-B C-B-V1
java -jar "$jar" extract DEMO-2026-11 C-B C-B-V1
```

В stdout команды extract выводится один JSON. Ключ proposal соответствует [контракту](../contracts/contract-term.schema.json). Для каждого значения в evidence указаны имя файла и точная цитата. Сверьте documentHash с hash в inspect, а суммы, лимит и даты с исходным документом и реестром. Для утверждения используйте draft.termId и draft.expectedVersion из проверенного ответа в описанном выше POST approval. В [веб-интерфейс](../frontend/README.md#проверить-извлечение-тарифа) вставьте весь ответ.

При needs_review=true поля условий равны null. В ambiguities указана причина, draft равен null. Проверьте полноту периода, версию и реестр. Для неизвестного формата доступен ручной путь через inspect и draft. Не утверждайте условия при неустранённом расхождении. Ошибка проверки формата ответа завершает команду с ненулевым кодом. Извлечение тарифа не требует отдельной миграции.

### Проверка находок

В том же терминале повторяйте `request_job "$analyst_token" "$api/jobs/$run"` до SUCCEEDED или FAILED. После успешной сверки на чистом стенде с подтверждённым C-A выполните

```sh
findings=$(request_job "$analyst_token" "$api/findings?period=2026-11")
printf '%s\n' "$findings" | python3 -m json.tool
finding_id=$(printf '%s' "$findings" | python3 -c 'import json,sys; print(next(f["id"] for f in json.load(sys.stdin)["items"] if f["contractId"] == "C-A"))')
card=$(request_job "$analyst_token" "$api/findings/$finding_id")
printf '%s\n' "$card" | python3 -m json.tool
printf '%s' "$card" | python3 -c 'import json,sys; print(*json.load(sys.stdin)["evidenceIds"], sep="\n")' |
while IFS= read -r evidence_id; do
  request_job "$analyst_token" "$api/evidence/$evidence_id" | python3 -m json.tool
done
```

Для C-A ожидаются `CANDIDATE`, `potential` равный строке `"117500.00"` и валюта RUB. В доказательствах проверьте запись `S-A,C-A,2026-11,147,ACCEPTED` и цитату о тарифе. Если подтверждений нет, список на чистом стенде будет пустым. После подтверждения повторите расчёт с новым ключом.

Для интерфейса контролёра [OpenAPI 0.4.0](../contracts/openapi.yaml) добавляет две операции с теми же ролями чтения.

- `GET /api/v1/overview?period=2026-11&q=C-A&status=CANDIDATE&offset=0` возвращает dashboard, findings и blocks. Обязателен только period. Поиск по подстроке ID без учёта регистра, фильтр статуса и смещение применяются только к findings. Для следующей страницы при truncated=true увеличьте offset на 100.
- `GET /api/v1/findings/{findingId}/breakdown?revisionId={revisionId}` возвращает expected, invoiced и подписи sources в порядке evidenceIds. Запрашивайте содержимое источника отдельно по evidenceId. Если ревизия уже сменилась, вернётся 404.

Исходный список `GET /api/v1/findings` требует один параметр `period` в формате YYYY-MM. Порядок выдачи — по убыванию суммы, затем по ID. При более чем 100 находках возвращаются первые 100 и `truncated=true`. Карточка показывает текущую активную ревизию. Сохраняйте `revisionId` и `evidenceIds` из одного ответа. Ссылки на доказательства остаются привязаны к этой ревизии после пересчёта.

### Инструменты расследования

Для проверки 3.2 выберите находку со статусом CANDIDATE до решения контролёра. При локальном запуске JAR в том же терминале из backend используйте карточку из предыдущего шага.

```sh
revision_id=$(printf '%s' "$card" | python3 -c 'import json,sys; print(json.load(sys.stdin)["revisionId"])')
RR_TENANT=DEMO RR_ACTOR=demo-analyst RR_ROLE=ANALYST java -jar "$jar" tools "$finding_id" "$revision_id" | python3 -m json.tool
```

Если используете [стенд Compose](../frontend/README.md), выполняйте команды из корня проекта. Сначала пересоберите стенд через `./scripts/ui.sh up`. На свежем стенде загрузите пример через `./scripts/ui.sh demo` один раз. Под ролью аналитика откройте «Сводку», выберите строку «На проверке» и скопируйте UUID из строк «Дело» и «Ревизия» одной карточки.

```sh
finding_id='UUID-дела'
revision_id='UUID-ревизии'
./scripts/ui.sh tools "$finding_id" "$revision_id" | python3 -m json.tool
```

Если открытых дел нет, выполните `./scripts/ui.sh demo-more` и возьмите идентификаторы [DEMO-J или DEMO-K](../frontend/README.md#дополнительные-находки).

В ответе восемь разделов по именам [инструментов](../docs/04-ai/03-tools.md). Для C-A в исходном примере проверьте следующие значения.

| Поле | Результат |
|---|---|
| getContractTerms.data.term.included_qty | 100 |
| listServiceEvents.data.acceptedQuantity | 147 |
| listInvoices.data.invoiced | "150000.00" |
| listPayments.data.items | Один платёж P-A из исходного снимка |
| getCalculation.data.potential | "117500.00" |
| getEvidence.data.excerpt | Цитата тарифа |

Для каждого успешного вызова error равен null. CLI читает первую страницу каждого списка. При NOT_FOUND заново откройте актуальную карточку и проверьте оба UUID. При NOT_CANDIDATE по делу уже принято решение. Историю расчёта можно проверить через [экспорт](#сводка-и-экспорт). Если открытых дел нет, используйте `./scripts/verify_m2.sh` из корня проекта. Скрипт проверяет инструменты в отдельной временной базе.

### Расследование по ревизии

После миграции V7 запустите API. В том же терминале с функциями request_job и read_job_id из примера выше выберите открытое дело. Команда POST не принимает тело. Ключ используйте повторно только для повтора того же запроса.

```sh
key="investigation-$(openssl rand -hex 12)"
job_id=$(request_job "$analyst_token" -X POST -H "Idempotency-Key: $key" "$api/findings/$finding_id/investigations" | read_job_id)
request_job "$analyst_token" "$api/jobs/$job_id"
```

Дождитесь SUCCEEDED, повторяя последнюю команду. При FAILED переходите к ручной проверке. Для чтения результата выполните

```sh
request_job "$analyst_token" "$api/jobs/$job_id/investigation" | python3 -m json.tool
```

Сверьте findingId и revisionId с открытой карточкой. При stale=true повторно откройте дело. При INCONCLUSIVE проверьте исходные документы вручную. SUPPORTED означает совпадение проверенного шаблона и ссылок с расчётом. Решение принимает контролёр. Ссылки conclusion.evidence_ids можно открыть через GET /api/v1/evidence/{evidenceId}. До публикации результата GET заключения возвращает 404. При повторном POST с тем же ключом для другого дела возвращается 409.

[Ручная проверка в интерфейсе](../frontend/README.md#проверить-расследование) · [Лимиты и допущения](../docs/04-ai/02-agent-loop.md).

### Решение контролёра

После миграции до V7 и проверки карточки и доказательств C-A в том же терминале возьмите rowVersion именно из просмотренной карточки. Пример частичного подтверждения на синтетических данных

```sh
version=$(printf '%s' "$card" | python3 -c 'import json,sys; print(json.load(sys.stdin)["rowVersion"])')
request_job "$controller_token" -H 'Content-Type: application/json' \
  -d "{\"decision\":\"CONFIRM\",\"expectedVersion\":$version,\"confirmedAmount\":\"100000.01\",\"reason\":\"Сверены договор и счёт C-A\"}" \
  "$api/findings/$finding_id/review" | python3 -m json.tool
request_job "$analyst_token" "$api/findings/$finding_id" | python3 -m json.tool
```

Ответ 200 содержит CONFIRMED и новую rowVersion. Поле potential сохраняет исходные 117500.00. Подтверждённая сумма хранится в finding_review. В схеме ответа Finding отдельного поля для неё нет. Для проверки отклонения на другой открытой находке используйте REJECT, её актуальную версию, явную сумму "0.00" и основание. По [D10](../docs/01-project/06-decisions.md#d10-сумма-решения-контролёра) для CONFIRM действует `0 < confirmedAmount <= potential`. Для обоих решений обязательны сумма и непустое основание.

Повтор решения и устаревшая версия дают 409. Перечитайте карточку и проверьте ревизию перед дальнейшими действиями. Для чужого клиента ответ 404, без роли CONTROLLER — 403. Превышение potential, неверный формат суммы, пустое основание и дополнительные поля дают 422. После изменения входов новая ревизия требует отдельного решения.

### Учёт поступлений

Продолжайте в том же терминале после подтверждения 100 000,01 ₽ по C-A. Этот сценарий регистрирует уже полученные дополнительные платежи. Приложение не выставляет счёт и не переводит деньги.

1. Создайте новый синтетический снимок с дополнительным счётом и двумя поступлениями. У исходного снимка и эталонных файлов в репозитории сохранятся прежние хеши.

```sh
python3 - "$tls_dir/demo.zip" "$tls_dir/receipts.zip" <<'PY'
import hashlib, json, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as src:
    manifest = json.loads(src.read("manifest.json"))
    files = {name: src.read(name) for name in manifest["files"]}
manifest["snapshot_id"] = "DEMO-2026-11-receipts"
files["invoices.csv"] = files["invoices.csv"].rstrip(b"\r\n") + b"\r\nI-extra,C-A,2026-11,100000.01,ACTIVE\r\n"
files["payments.csv"] = files["payments.csv"].rstrip(b"\r\n") + (
    b"\r\nextra-1,I-extra,60000.00,2026-12-15\r\nextra-2,I-extra,40000.01,2026-12-15\r\n")
manifest["files"] = {name: hashlib.sha256(data).hexdigest() for name, data in files.items()}
with zipfile.ZipFile(sys.argv[2], "w", zipfile.ZIP_DEFLATED) as dst:
    dst.writestr("manifest.json", json.dumps(manifest))
    for name, data in files.items():
        dst.writestr(name, data)
PY
receipts=$(request_job "$token" -H 'Idempotency-Key: demo-receipts' -F "snapshot=@$tls_dir/receipts.zip" "$api/imports" | read_job_id)
request_job "$token" "$api/jobs/$receipts"
```

2. Повторяйте последний GET до SUCCEEDED. Для проверки поступлений достаточно импорта. Запуск новой сверки изменит ревизию и потребует повторного решения. Проверьте вручную связь платежей с делом и укажите основание в reason. Прочитайте карточку и убедитесь, что статус CONFIRMED.

```sh
reviewed=$(request_job "$controller_token" "$api/findings/$finding_id")
printf '%s\n' "$reviewed" | python3 -m json.tool
read_version() { python3 -c 'import json,sys; print(json.load(sys.stdin)["rowVersion"])'; }
record_receipt() {
  request_job "$controller_token" -H "Idempotency-Key: receipt-$1" -H 'Content-Type: application/json' \
    -d "{\"paymentId\":\"extra-$1\",\"allocationId\":\"demo-part-$1\",\"amount\":\"$2\",\"expectedVersion\":$3,\"reason\":\"Сверены I-extra и платёж extra-$1 по C-A\"}" \
    "$api/findings/$finding_id/recoveries"
}
v1=$(printf '%s' "$reviewed" | read_version)
partial=$(record_receipt 1 60000.00 "$v1")
printf '%s\n' "$partial" | python3 -m json.tool
```

3. Проверьте PARTIALLY_RECOVERED. Передайте версию из первого ответа для второго платежа.

```sh
v2=$(printf '%s' "$partial" | read_version)
record_receipt 2 40000.01 "$v2" | python3 -m json.tool
request_job "$analyst_token" "$api/findings/$finding_id" | python3 -m json.tool
```

Ожидайте RECOVERED. Поле potential сохраняет значение 117500.00. Сумма двух записей в recovery_allocation равна 100000.01. При повторе исходного запроса с прежним ключом сервер вернёт исходный ответ. Чтобы узнать актуальный статус, запросите карточку.

Для запроса нужны роль CONTROLLER, Idempotency-Key, уникальный allocationId, paymentId, положительная сумма строкой с двумя десятичными знаками, expectedVersion и непустое основание. Конфликт ключа, версии, повтор allocationId и отсутствие подтверждения дают 409. Ненайденный платёж или дело другого клиента дают 404. При превышении остатка платежа или подтверждённой суммы сервер вернёт 422.

### Сводка и экспорт

После двух поступлений из примера выше сохраните сводку за месяц оказания услуг и расчёт из ранее открытой карточки C-A. Выполните в том же терминале с реквизитами приложения.

```sh
request_job "$analyst_token" "$api/dashboard?period=2026-11" > "$tls_dir/dashboard.json"
python3 -m json.tool "$tls_dir/dashboard.json"
revision_id=$(printf '%s' "$card" | python3 -c 'import json,sys; print(json.load(sys.stdin)["revisionId"])')
RR_TENANT=DEMO RR_ACTOR=local-analyst RR_ROLE=ANALYST java -jar "$jar" export "$finding_id" "$revision_id" > "$tls_dir/card.json"
python3 -m json.tool "$tls_dir/card.json"
```

На чистом стенде с согласованным тарифом только для C-A ожидайте следующие значения.

| Поле сводки | Значение | Как проверить |
|---|---:|---|
| `potential` | "0.00" | По C-A уже принято решение |
| `confirmed` | "100000.01" | Сумма, которую подтвердил контролёр |
| `recovered` | "100000.01" | Два поступления по делу, 60000.00 и 40000.01 |
| `blockedCount` | 7 | Для остальных семи договоров расчёт заблокирован |

Суммы указаны в рублях без НДС. Не складывайте показатели. Поступления относятся к месяцу услуг независимо от даты платежа. Сводка учитывает все дела, даже если список обрезан до 100 строк.

В `card.json` проверьте исходную разницу `117500.00`, формулу, версию правила, хеши, строки CSV и цитату с указанием источника. Экспорт отражает расчёт до решения и поступлений. Для повторной выгрузки после пересчёта используйте сохранённую пару идентификаторов. Доступны роли ANALYST, CONTROLLER и AUDITOR. В CLI клиента и роль задаёт доверенный локальный процесс.

### Завершение проверки API

После проверки остановите сервер и удалите временный архив и сертификат.

```sh
kill "$api_pid"
unset token controller_token controller_digest analyst_token digest analyst_digest bearer RR_API_IDENTITIES SERVER_SSL_KEY_STORE SERVER_SSL_KEY_STORE_PASSWORD
```

Не сохраняйте токены в репозитории. Массив RR_API_IDENTITIES задаёт соответствие SHA-256 токена, клиента, сотрудника и роли. Отзыв требует удаления записи и перезапуска процесса. Автоматического истечения срока у локальных токенов нет.

| Маршрут | Роль | Ответ |
|---|---|---|
| POST /api/v1/imports | ADMIN | 202, задание импорта ZIP |
| POST /api/v1/runs | ANALYST | 202, задание расчёта |
| GET /api/v1/contract-terms/{termId}/approval | CONTROLLER, автор черновика | 200, источник и статус PENDING или APPROVED |
| POST /api/v1/contract-terms/{termId}/approval | CONTROLLER, автор черновика | 200, termId и APPROVED |
| GET /api/v1/jobs/{jobId} | ADMIN для импорта, ANALYST для расчёта, AUDITOR для обоих | 200, id, status и correlationId |
| POST /api/v1/findings/{findingId}/review | CONTROLLER | 200, карточка с решением и новой rowVersion |
| GET /api/v1/dashboard?period=YYYY-MM | ANALYST, CONTROLLER, AUDITOR | 200, сводка за месяц |
| POST /api/v1/findings/{findingId}/recoveries | CONTROLLER | 200, карточка после учёта поступления |
| GET /api/v1/findings?period=YYYY-MM | ANALYST, CONTROLLER, AUDITOR | 200, items и truncated |
| GET /api/v1/findings/{findingId} | ANALYST, CONTROLLER, AUDITOR | 200, карточка с revisionId и evidenceIds |
| GET /api/v1/evidence/{evidenceId} | ANALYST, CONTROLLER, AUDITOR | 200, фрагмент, путь, SHA-256 и позиция |

POST imports, runs и recoveries требуют один непустой Idempotency-Key до 256 символов. Область ключа — клиент и операция. Сравниваются байты ZIP без multipart-обёртки или нормализованные поля JSON. Для другого содержимого с тем же ключом возвращается 409. Без Bearer ответ 401, без прав 403, для чужого или неизвестного объекта 404. Ошибка параметров или несовпадение периода даёт 422. Ошибки содержимого ZIP определяются асинхронно. При FAILED код причины доступен в api_job.error_code и аудите JOB_FAILED по correlationId.

Лимиты стенда — архив и каждый файл до 25 000 000 байт, распакованный набор до 100 000 000 байт, до 2048 записей ZIP, JSON до 16 384 байт. Принимается одна часть snapshot. В корне архива ожидаются manifest.json и перечисленные файлы с путями по CSV-контракту. Пакет остаётся в PostgreSQL до завершения задания. Временный ZIP удаляется после разбора. Не отправляйте реальные данные.

При обновлении с V2–V5 проверьте резервную копию и остановите старый сервер перед migrate. При откате остановите обработчики и восстановите копию в отдельной БД. Не редактируйте применённые миграции.

## Документы M2.3

В ZIP или каталоге снимка укажите в contracts.csv поле document_ref, например `contracts/C-A.pdf` или `contracts/C-B.docx`. В manifest.json внесите SHA-256 исходных байтов документа и обновлённого CSV. Удалите из manifest ссылки на заменённые файлы. Изменение источника требует нового snapshot_id и новой проверки. Старые подтверждения не переносятся.

В inspect поле segments содержит страницы PDF либо абзацы основной части Word, включая текст заголовков. В text они соединены символом LF. Для Markdown используется исходный текст. Цитата должна встречаться ровно один раз и целиком лежать внутри одного сегмента. Номер page или paragraph начинается с единицы. Контролёр отвечает за смысл цитаты. Документ без извлекаемого текста нельзя подтвердить, расчёт останется BLOCKED.

Ограничения синтетического стенда — PDF без шифрования до 250 страниц, DOCX WordprocessingML Transitional до 512 записей, 10 МБ после распаковки и 20 000 абзацев. До миллиона символов извлечённого содержимого на документ и 10 миллионов на набор. OCR, точное воспроизведение вёрстки, проверка цифровой подписи, скрытого текста и исправлений Word не поддерживаются. Для пилота нужны изоляция парсера, проверка файлов и согласование хранения.
