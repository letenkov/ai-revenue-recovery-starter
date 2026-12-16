# Operations runbook and observability

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Metrics: import errors/count/duration, DQ blocked by reason, reconciliation duration and findings, job queue age, model latency/tokens/cost, tool errors and budget exhaustion, audit failures, storage capacity. Structured logs correlation_id, tenant pseudonym, job_id, safe error code; no raw sensitive payload. Trace external calls and job span; alert on repeated job failures, blocked rate spike, backup failure, auth anomalies.

| Incident | First response |
|---|---|
| Import failure | Check report and checksum; correct source, re-upload new snapshot |
| Duplicate findings | Stop run, verify key/input hash, never delete evidence manually |
| LLM unavailable | Disable AI, manual workflow continues |
| Wrong amount | Freeze affected rule version, preserve cases, re-run after review |
| Suspected breach | Isolate, revoke tokens, preserve audit, contact owner |
| Database loss | Restore DB + matching document snapshot, validate hashes, run golden smoke |

Daily backup proposed: encrypted DB dump + object manifest/files, access-restricted separate storage. Verify restore into isolated environment before pilot and periodically; record elapsed time and lost interval. No real data in support tickets. Postmortem covers impact, cause, remediation, owner and due date.

## RA-12 · Восстановление PostgreSQL 17

### Учебная авария

Из корня проекта с Docker Compose, Node.js, Python 3 и Chrome выполните

```sh
node --test scripts/test_backup.mjs
RR_TEST_UI_PORT=18448 ./scripts/verify_ui.sh
cat .rr-local/restore-report.json
```

Дождитесь кода 0 и строки `PASS: separate cluster`. Отчёт относится к последнему успешному запуску. При ошибке сверяйте время backupStartUtc, предыдущий отчёт может остаться на диске. Полный сценарий входит в `./scripts/verify_m3.py` и CI. Вручную запускать check_m2_restore.py на действующем стенде нельзя.

После работы Chrome скрипт фиксирует эталонный дашборд, экспорт C-A и контрольные суммы строк каждой таблицы public. В дамп входят исходные файлы и манифесты из source_file, тексты договоров, решения, поступления, история расследований и аудит. Отдельного хранилища документов в этой версии нет. Скрипт проверяет SHA-256 каждого файла, состав манифеста и его связь со снимком.

1. Сделать `pg_dump -Fc` от rr_migrator. Зашифровать с помощью AES-256-GCM. Подтвердить неизменность данных во время копирования.
2. Выполнить контрольный экспорт после снимка. Остановить исходные web и postgres. К этому моменту появилась ровно одна дополнительная запись аудита.
3. Поднять другой проект Compose на том же Docker-хосте с отдельными сетью, томом и паролями БД. Сверить различие system_identifier и пустоту схемы public. Роли и пустую БД создаёт 01-databases.sql. Проверить подлинность архива до передачи данных pg_restore. Восстановить одной транзакцией.
4. До первого запроса приложения сверить содержимое таблиц с состоянием на момент копии, включая весь аудит. Проверить права приложения и восемь финансовых эталонов. Контрольная запись после снимка должна отсутствовать.
5. Выполнить миграции, запустить web. Сравнить ответ HTTPS API дашборда и побайтно экспорт C-A. Подтвердить две новые записи аудита. После прогона удалить оба временных проекта, ключ и архив. Остаётся только отчёт с метриками восстановления.

### Копия для отдельного упражнения

Следующий пример предназначен для небольшой доверенной синтетической базы. Нужны Bash, клиенты PostgreSQL 17 и профили libpq `rr_dr_source` и `rr_dr_empty` для rr_migrator на разных экземплярах. Настройте их вне репозитория. Переменная RR_KEY указывает на отдельный закрытый файл из 32 случайных байтов, RR_STORE — на защищённый каталог резервных копий. Сформируйте ключ заранее и храните отдельно от архива. Не заменяйте ключ до проверки всех связанных копий. Архив помещается в память целиком.

```bash
set -euo pipefail
umask 077
backup_dir=$(mktemp -d "${RR_STORE:?}/rr.XXXXXXXX")
PGSERVICE=rr_dr_source pg_dump -Fc |
  node scripts/backup.mjs seal "${RR_KEY:?}" > "$backup_dir/db.rrpg.partial"
mv "$backup_dir/db.rrpg.partial" "$backup_dir/db.rrpg"
shasum -a 256 "$backup_dir/db.rrpg"
```

Запишите в отдельный журнал время начала UTC, версию сервера, версию схемы, коммит приложения, идентификатор ключа, SHA-256 архива и контрольные итоги. Сохраните совместимые образы, JAR, интерфейс и конфигурацию отдельно. Дамп одной БД не создаёт роли, TLS-сертификаты и токены. Проверяйте доступ к ключу при каждой репетиции.

При аварии остановите запись и зафиксируйте время. Сохраните исходный том. Выберите последнюю проверенную копию, сверьте хеш с журналом. Подготовьте новый изолированный экземпляр с пустой базой и теми же именами ролей. До восстановления проверьте адрес назначения и идентификатор кластера с администратором. Укажите файл копии в RR_ARCHIVE.

```bash
set -euo pipefail
export PGSERVICE=rr_dr_empty
test "$(psql -XAt -v ON_ERROR_STOP=1 -c "select count(*) from pg_tables where schemaname='public'")" = 0
node scripts/backup.mjs open "${RR_KEY:?}" < "${RR_ARCHIVE:?}" |
  pg_restore --single-transaction --exit-on-error -d 'service=rr_dr_empty'
```

При ошибке аутентификации, несовпадении сумм, документов, аудита или прав оставьте запись отключённой. Проверьте ключ и целостность копии, повторите на новом томе с последней пригодной копией. Не применяйте --clean к исходной базе. До переключения проверьте приложение совместимой версии, сверьте контрольные итоги и согласуйте обработку событий за потерянный интервал. Переключение и возобновление записи выполняет ответственный за стенд по согласованию с владельцем данных.

### Метрики и границы

- recoveryPointAgeSeconds — время от начала создания копии до начала остановки источника. Это консервативная оценка возраста снимка. Контрольная потеря в упражнении составляет одну запись аудита.
- recoverySeconds — от начала остановки до завершения прикладной сверки. Время подготовки исходной синтетики и резервирования сюда не входит.
- backupSeconds включает создание дампа и шифрование. archiveSha256 относится к зашифрованному файлу.

[Предварительные цели](../05-security/02-nfr.md) составляют 24 часа для RPO и 4 часа для RTO. Один локальный прогон не проверяет суточное расписание, потерю хоста, доставку копии из удалённого хранилища и время согласований. Перед пилотом согласуйте ответственного, хранение и удаление копий, настройте оповещения о сбое и возрасте последней пригодной копии. При изменении схемы или хранилища повторите проверку, включая согласованный снимок внешних документов при их появлении.
