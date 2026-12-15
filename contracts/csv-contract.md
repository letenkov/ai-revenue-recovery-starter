# CSV data contract v0.1
UTF-8, comma delimiter, header, RFC 4180 quoting. All IDs opaque nonempty strings, tenant supplied by auth, not CSV. Period YYYY-MM, dates ISO YYYY-MM-DD. Monetary input decimal strings nonnegative, max 2 decimals, RUB, no VAT. Quantity nonnegative integer. Each file belongs to one selected snapshot. Empty file with header allowed only with attested coverage. Reject bad refs/duplicates with different values; exact duplicate rows deduplicate. Files and hashes in manifest; no silent cross-snapshot joins.

| File | Columns | Key |
|---|---|---|
| contracts.csv | contract_id,version_id,effective_from,effective_to_exclusive,base_fee,included_qty,overage_price,currency,approval_status,document_ref | contract_id+version_id |
| service_events.csv | event_id,contract_id,period,quantity,status | event_id |
| invoices.csv | invoice_id,contract_id,period,amount,status | invoice_id |
| payments.csv | payment_id,invoice_id,amount,paid_at | payment_id |
| coverage.csv | contract_id,period,service_complete,invoice_complete,as_of,billing_due_date,exceptions,attested_by | contract_id+period |

Status enums: approval APPROVED/PENDING; event ACCEPTED/CANCELLED/UNKNOWN; invoice ACTIVE/VOID (other values quarantined or blocked); completeness true/false; exceptions NONE/UNRESOLVED. document_ref identifies immutable document fixture; production approval requires exact source span and user/time audit. CSV approval in golden data only: production cannot trust imported approval without review. Coverage attestation in fixture is synthetic; prod authenticated data owner attests. Payments optional for gap; must reference known invoice for recovery. No negative rows, credit notes out of scope. See fixtures/manifest.json.
