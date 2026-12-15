# Contract Intelligence и RAG

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


Pipeline: upload → MIME/size validation → text extraction → split by page/paragraph/section → LLM structured proposal → JSON schema validation → source span verification → human approval → effective term. For PDF preserve page; DOCX preserve paragraph/heading; unsupported scanned docs BLOCKED. Source span must be actual substring in immutable text. Do not treat confidence as calibrated probability. Ambiguous values/exception → needs_review with nulls. Validate effective dates, currency, amount, version coverage. Never infer defaults missing from contract.

Optional RAG: index by tenant, document version and clause; filter before retrieval, hybrid text/vector search, rerank only if needed. No cross-tenant shared unfiltered retrieval. Store chunk hash, embedding model/version; reindex on version change; keep historical versions available by effective date. Baseline direct extraction first. Evaluate recall of clause retrieval, source correctness and latency before adding vector store.

Schema: contracts/contract-term.schema.json. Prompt: prompts/extract-contract.md. AI output is proposal only; controller approval is a separate non-AI command.
