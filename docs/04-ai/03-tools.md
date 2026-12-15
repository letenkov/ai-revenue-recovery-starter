# Tool catalogue and authorization

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


| Tool | Args (tenant implicit) | Returns |
|---|---|---|
| getFinding | findingId | pinned revision, deterministic amounts |
| getContractTerms | contractId, period | approved term + span, version |
| getCoverage | contractId, period | completeness, cutoff, exceptions |
| listServiceEvents | contractId, period, cursor | accepted/cancelled, aggregate, refs |
| listInvoices | contractId, period, cursor | status, amounts, refs |
| listPayments | contractId, period, cursor | optional settlement context |
| getEvidence | evidenceId | scoped excerpt/ref |
| getCalculation | findingId | rule_version, input_hash, operands |

Server ignores supplied tenant and rejects IDs outside pinned case. Cursor and max 100 rows; return aggregates and bounded excerpts. No createFinding tool: backend creates candidate from rules; draft is persisted by trusted orchestrator after validation. Tool errors typed, no raw stack traces. Allowed purposes: rule verification and evidence assembly. Schema and contract tests enforce bounded arguments. Provider tool output remains untrusted data for subsequent model context.
