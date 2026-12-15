# API и jobs

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Machine-readable draft: `contracts/openapi.yaml`. All protected endpoints derive tenant from identity; `contractId`, `findingId`, `jobId` never grant access. Bearer auth over TLS. Use cursor pagination later; MVP list bounded to 100. POST run and import with Idempotency-Key; retries return original job for identical payload, 409 for conflicting payload. Job status PENDING/RUNNING/SUCCEEDED/FAILED; failure has safe code and correlationId. Review uses expectedVersion; stale version → 409. Errors use JSON problem envelope. Input money strings decimal with two digits; output uses same. No unrestricted SQL, invoice write or payment endpoint.

Contract approval and recovery endpoints are required by FR-03/09, see API spec. Export evidence rendered from immutable revision, not latest mutable sources. API contract is preliminary and must be implemented/tested before integration.
