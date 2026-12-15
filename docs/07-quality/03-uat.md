# Pilot UAT and demo script

> AI Revenue Recovery | v0.1 | Проект для согласования | 15.12.2026


1. Controller opens demo tenant; import provided synthetic source set and inspect DQ.
2. Open C-A contract, inspect source clause, approve term; other fixture terms pre-approved for core smoke.
3. Run November 2026 reconciliation; verify C-A 117500.00, C-B CLEAR despite unpaid balance, C-C BLOCKED, other outcomes match expected.csv.
4. Open evidence and calculation, run investigation (mock or approved model), verify no amount change.
5. Approve with reason, attempt stale update and forbidden cross-tenant operation (must fail).
6. Record synthetic extra payment only after it exists in a new verified snapshot; check no duplicate allocation and recovered <= confirmed.
7. Export report; verify financial stages separate and blocked visible. Simulate provider down and backup restore.

Sign-off template: customer / date / build / data snapshot / scenario / actual / expected / pass-fail / issue / owner / signature. Go/no-go requires CFO, technical owner and security sign-off. No actual customer data or financial action in demo.
