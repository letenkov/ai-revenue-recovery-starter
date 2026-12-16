# Deployment and environments

M1 includes [local PostgreSQL via Compose](../../README.md#локальный-postgresql) in the repository root.
M2.8 adds a [local HTTPS UI and API](../../frontend/README.md) via `./scripts/ui.sh up`. Compose runs PostgreSQL, a one-shot Flyway migration and Spring Boot serving the browser bundle. The default Compose file alone still starts only PostgreSQL.

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Local: Docker Compose services postgres, backend, frontend, object storage (MinIO-compatible or local adapter), mock LLM; optional approved provider profile. Dev/test synthetic only. Pilot single host or customer-approved environment; reverse proxy TLS, database and object store private, no exposed admin ports. Production Kubernetes is deferred. Pin image digests/dependency versions after compatibility verification; Flyway migrations; separate migration/runtime roles; backup before migration. Secrets via environment injection or secret store, not repo.

Proposed repository directories: backend/, frontend/, infra/compose/, docs/, contracts/, fixtures/, scripts/. Expected commands after implementation: `./mvnw verify` in backend, `npm ci && npm test && npm run build` in frontend, `docker compose up -d` using documented compose file. Use the M2.8 wrapper for the runnable local stack. Object storage and model services remain planned. Health/readiness endpoints check required dependencies; AI unavailable degrades to manual mode. Deploy using immutable artifacts and rollback plan (database migrations forward-compatible or restore tested backup).
