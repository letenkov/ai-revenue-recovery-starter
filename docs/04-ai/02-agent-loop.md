# Investigation Agent

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Trigger: existing CANDIDATE. Agent receives finding_id and scoped context; server pins tenant, snapshot, revision. The agent plans next lookup, invokes whitelisted tools, examines results, tests alternative explanations and drafts structured conclusion. It cannot change calculated amounts, approve, create invoice, update ERP, access arbitrary SQL or network.

```mermaid
stateDiagram-v2
 [*] --> LOAD
 LOAD --> PLAN
 PLAN --> TOOL
 TOOL --> CHECK
 CHECK --> PLAN: more evidence and budget
 CHECK --> VALIDATE: sufficient evidence
 CHECK --> MANUAL: budget or ambiguity
 VALIDATE --> DRAFT: all refs verified
 VALIDATE --> MANUAL: invalid refs
 DRAFT --> [*]
 MANUAL --> [*]
```

Proposed limits: 8 tool calls, 6 model turns, 60s total, 12k total tokens, configurable cost cap; abort if any cap hit, report INCONCLUSIVE. Tool timeouts 5s, one retry for transient read errors within budget. No recursive agent spawning. Persist run model id, prompt version/hash, tool args/result hashes, durations, tokens, outcome and safe summary; not hidden reasoning. Human review independent. If data changed, mark draft stale; do not attach to new revision.
