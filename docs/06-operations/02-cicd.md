# CI/CD and release quality gates

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Pipeline: formatting/lint → Java unit tests → frontend checks → migration/integration tests (Testcontainers) → golden fixture comparison → API schema validation → security/secret scan → build images/SBOM → optional AI eval (mock required, approved provider only) → publish signed artifacts after approval. No secrets in PRs or fork jobs. Branch protection and review for financial rule changes. Versions SemVer; include migration notes and compatibility. Each release records rule/prompt/model versions and fixture checksum. Deploy to test then pilot with smoke tests and go/no-go. No production deploy without explicit approval.

## 4.1 · RA-01 · Проверки репозитория

У локального образа PostgreSQL без публикации в реестре может отсутствовать purl. Скрипт сверяет ImageID из Trivy с SHA-256 конфигурации собранного образа из `docker image inspect`. Несовпадение или отсутствие идентификатора останавливает проверку. Этот идентификатор отличается по назначению от digest манифеста в реестре.

[GitHub Actions](../../.github/workflows/ci.yml) запускается для PR в main, push в main и по запросу workflow_dispatch. Среда ubuntu-24.04, Node.js 26.15.0, JDK 21 и Maven 3.9.9 в закреплённом образе. Actions закреплены по SHA, загружаемые Linux-архивы actionlint и Trivy проверяются по SHA-256. У задания есть contents: read. Checkout не сохраняет учётные данные. Секреты репозитория, токены провайдера и внешняя LLM не требуются. Публикации образов и развёртывания нет.

1. [check.sh](../../scripts/ci/check.sh) проверяет workflow, ошибки ShellCheck, синтаксис Python, тесты обработки отчётов, OpenAPI и контракт заключения. Для валидатора есть отдельный lock-файл в scripts/ci. Внешние ссылки при разборе схем отключены. Trivy проверяет на секреты рабочие копии отслеживаемых файлов. История Git, файлы вне индекса и локальные данные стенда не входят в область проверки. Совпадение или ошибка сканера останавливают прогон. Содержимое найденных строк не публикуется.
2. [verify_m3.py](../../scripts/verify_m3.py) запускает всю [приёмку M3](../../README.md#приёмка-m3). Используются существующие временные проекты Compose с PostgreSQL, Flyway и Chrome. Проверяются синтетические эталоны, HTTP API, роли, локальные имитации и восстановление в пределах одного кластера. Второго набора интеграционных тестов на Testcontainers нет.
3. [sbom.sh](../../scripts/ci/sbom.sh) собирает три документа CycloneDX и проверяет их состав. Затем Trivy загружает базу уязвимостей, читает каждый документ и формирует отчёт по HIGH и CRITICAL. Проверяется наличие результатов для каждого ожидаемого типа пакетов. Ошибка загрузки базы, пропуск сканирования или пустой состав прерывают задание.
4. После успешного сканирования GitHub хранит семь JSON-файлов в артефакте dependency-reports с SHA коммита семь дней. В сводке задания видны количества совпадений. В PR и push критические совпадения дают предупреждение. При ручном запуске последняя проверка возвращает ошибку, если есть хотя бы одно CRITICAL. Это отдельная проверка готовности к выпуску. HIGH также требуют разбора. Настройки защиты ветки и согласование релиза остаются у владельца.

### Локальный запуск

К [зависимостям M3](../../README.md#приёмка-m3) добавьте Git, tar, actionlint 1.7.12, ShellCheck и Trivy 0.77.0. Нужен доступ к Maven Central, npm, реестру образов и базе Trivy. Выполните из корня проекта

```sh
./scripts/ci/check.sh
./scripts/verify_m3.py
./scripts/ci/sbom.sh
python3 scripts/ci/report.py gate artifacts/ci
```

Используйте файлы после успешного завершения sbom.sh. При ошибке сборки остаются результаты предыдущего запуска. Для локального разбора секрета используйте Trivy в отдельной чистой копии нужной ревизии без .env и .rr-local. Не отправляйте строки с секретами в журналы или задачи.

### Состав отчётов

| Файлы в artifacts/ci | Что проверяется |
|---|---|
| backend.cdx.json и backend.scan.json | Разрешённые Maven-зависимости профиля postgres без test. CycloneDX Maven Plugin 2.9.1. У корневого компонента убраны описание, лицензия и ссылки родительского Spring Boot. Лицензия проекта остаётся вопросом D07. |
| frontend.cdx.json и frontend.scan.json | npm sbom по package-lock.json с зависимостями разработки и платформенными пакетами. Имя корневого компонента берётся из package.json. Состав шире итогового браузерного файла. |
| postgres.cdx.json и postgres.scan.json | Собранный образ infra/postgres на архитектуре исполнителя. Trivy определяет пакеты Alpine и поддерживаемые двоичные файлы. Версия PostgreSQL проверяется отдельно запуском postgres --version без сети и сохраняется в свойстве recovery:server-version. |
| summary.json | Количество компонентов, совпадений по уровням, версия Trivy, время сканирования и хеш каждого SBOM. |

Список Maven формируется из POM без сверки содержимого готового JAR. Версия сервера в свойствах контейнера сама по себе не доказывает проверку уязвимостей в исполняемом файле PostgreSQL. Отдельно проверяйте поддержку и патчи сервера. Инструменты сборки, образ Maven/JDK, хост, Chrome и вспомогательные зависимости scripts/ci в эти три документа не входят. Числа могут измениться после обновления базы сканера или при смене архитектуры. Подпись, размещение релиза и права доступа к пилотной среде в 4.1 не настраиваются.
