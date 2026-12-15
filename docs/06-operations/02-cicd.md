# CI/CD and release quality gates

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Pipeline: formatting/lint → Java unit tests → frontend checks → migration/integration tests (Testcontainers) → golden fixture comparison → API schema validation → security/secret scan → build images/SBOM → optional AI eval (mock required, approved provider only) → publish signed artifacts after approval. No secrets in PRs or fork jobs. Branch protection and review for financial rule changes. Versions SemVer; include migration notes and compatibility. Each release records rule/prompt/model versions and fixture checksum. Deploy to test then pilot with smoke tests and go/no-go. No production deploy without explicit approval.
