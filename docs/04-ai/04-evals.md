# AI evaluation and guardrails

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Dataset: fixtures/evals.jsonl + contracts and golden cases. Extend to at least 50 independently labelled cases before pilot; stratify by missing clauses, conflicting amendments, discounts, unusual formatting, injection and cross-tenant attempts. Split by contract/customer, not chunks; no test leakage into prompt tuning.

| Metric | Proposed pilot gate |
|---|---|
| Exact extraction of required fields on unambiguous set | >= 95% |
| Evidence span validity | 100% in accepted output |
| Correct abstention on critical ambiguous/injection set | 100% |
| Finding precision / recall (in-scope labelled) | >= 90% / >= 80% |
| Unauthorized tool calls executed | 0 |
| Hallucinated amounts in accepted conclusion | 0 |
| Calculation golden set | 100% |

Precision = TP/(TP+FP), recall = TP/(TP+FN); zero denominator reported N/A. Track confidence intervals/sample size; small fixture set is smoke only. Deterministic assertions first, human adjudication for semantics, LLM judge advisory only. Regression gate per prompt/model version; freeze test results and report latency/token/cost p50/p95. On failure disable AI path and use manual flow. No real data sent until policy approval.
