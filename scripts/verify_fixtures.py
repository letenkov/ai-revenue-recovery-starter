#!/usr/bin/env python3
"""Independent smoke check of synthetic fixtures; not application or full rules engine."""
import csv, json, hashlib, calendar
from pathlib import Path
from decimal import Decimal, ROUND_HALF_UP
from datetime import date
F=Path(__file__).resolve().parents[1]/'fixtures'
def read(name):
    with (F/name).open(encoding='utf-8',newline='') as f: return list(csv.DictReader(f))
def amount(x): return Decimal(x).quantize(Decimal('0.01'), rounding=ROUND_HALF_UP)
manifest=json.loads((F/'manifest.json').read_text(encoding='utf-8'))
for name,digest in manifest['files'].items():
    assert hashlib.sha256((F/name).read_bytes()).hexdigest()==digest, name
contracts=read('contracts.csv'); services=read('service_events.csv'); invoices=read('invoices.csv'); coverage=read('coverage.csv'); expected=read('expected.csv')
for e in expected:
    cid=e['contract_id']; c=next(x for x in coverage if x['contract_id']==cid); p=c['period']; start=date.fromisoformat(p+'-01'); end=date(start.year+(start.month==12),start.month%12+1,1)
    t=[x for x in contracts if x['contract_id']==cid and x['approval_status']=='APPROVED' and date.fromisoformat(x['effective_from'])<=start and date.fromisoformat(x['effective_to_exclusive'])>=end]
    if len(t)!=1 or c['service_complete']!='true' or c['invoice_complete']!='true' or c['as_of']<c['billing_due_date'] or c['exceptions']!='NONE':
        actual=('BLOCKED','','','')
    else:
        t=t[0]; q=sum(int(x['quantity']) for x in services if x['contract_id']==cid and x['period']==p and x['status']=='ACCEPTED')
        exp=amount(Decimal(t['base_fee'])+max(0,q-int(t['included_qty']))*Decimal(t['overage_price']))
        inv=amount(sum(Decimal(x['amount']) for x in invoices if x['contract_id']==cid and x['period']==p and x['status']=='ACTIVE'))
        gap=exp-inv; actual=('CANDIDATE' if gap>0 else 'CLEAR' if gap==0 else 'OVERBILLED_OUT_OF_SCOPE',str(exp),str(inv),str(gap))
    target=tuple(e[k] for k in ['outcome','expected_amount','invoiced_amount','gap'])
    assert actual==target,(cid,actual,target)
    print(cid, *actual)
print(f'PASS: {len(expected)} synthetic cases and manifest checksums')
