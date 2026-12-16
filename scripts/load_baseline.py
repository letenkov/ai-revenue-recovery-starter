"""M4.3: two concurrent reconciliations and ten authenticated HTTPS list readers."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import http.client
import io
import json
import math
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import threading
import time
import zipfile

from demo_more import local_tls, QUOTE

LOCAL = Path('.rr-local')
WAVES = 5
USERS = 10
CONTRACTS = 1000
PERIODS = ('2026-10', '2026-11')
NAMES = ('contracts', 'coverage', 'service_events', 'invoices')


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def snapshot(name, period, count=CONTRACTS):
    tables = {}
    for table in NAMES:
        with Path(f'fixtures/{table}.csv').open() as source:
            tables[table] = [source.readline().strip()]
    files = {}
    for n in range(count):
        cid = f'L{n:04d}'
        doc = f'contracts/{cid}.md'
        files[doc] = f'{QUOTE}\nSynthetic {cid}'.encode()
        tables['contracts'].append(f'{cid},V1,2026-01-01,2027-01-01,150000.00,100,2500.00,RUB,APPROVED,{doc}')
        tables['coverage'].append(f'{cid},{period},true,true,2026-12-15,2026-12-05,NONE,LOAD')
        for i in range(100):
            tables['service_events'].append(f'E{n}-{i},{cid},{period},{2 if i == 0 else 1},ACCEPTED')
        for i in range(10):
            tables['invoices'].append(f'I{n}-{i},{cid},{period},15000.00,ACTIVE')
    for table, rows in tables.items():
        files[table + '.csv'] = ('\r\n'.join(rows) + '\r\n').encode()
    manifest = dict(schema_version='0.1', snapshot_id=name, synthetic=True, tenant='DEMO',
                    period=period, as_of='2026-12-15',
                    files={k: hashlib.sha256(v).hexdigest() for k, v in files.items()})
    files['manifest.json'] = json.dumps(manifest, sort_keys=True).encode()
    require(max(map(len, files.values())) <= 25_000_000, 'File size limit')
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, 'w') as archive:
        for path, data in files.items():
            archive.writestr(zipfile.ZipInfo(path), data, compress_type=zipfile.ZIP_DEFLATED)
    return buf.getvalue()


def prepare():
    accounts = []
    for user in ['ADMIN', 'ANALYST'] + [f'reader{i}' for i in range(USERS)]:
        role = 'AUDITOR' if user.startswith('reader') else user
        token = role + '-' + secrets.token_hex(32)
        (LOCAL / user).write_text(token)
        accounts.append(dict(tenant='DEMO', actor=user, role=role,
                             sha256=hashlib.sha256(token.encode()).hexdigest()))
    with (LOCAL / 'demo.env').open('x') as out:
        for name in ('DB_PASSWORD', 'POSTGRES_PASSWORD', 'MIGRATOR_PASSWORD', 'RR_TLS_PASSWORD'):
            print(name + '=' + secrets.token_hex(24), file=out)
        print("RR_API_IDENTITIES='" + json.dumps(accounts) + "'", file=out)


def sql(query):
    return subprocess.check_output(['docker', 'compose', '-p', os.environ['RR_UI_PROJECT'], '--env-file',
        '.rr-local/demo.env', '-f', 'compose.yaml', 'exec', '-T', 'postgres', 'psql', '-XqAt',
        '-v', 'ON_ERROR_STOP=1', '-U', 'app', '-d', 'revenue_recovery'], input=query, text=True).strip()


class Client:
    def __init__(self, user, tls):
        self.conn = http.client.HTTPSConnection('127.0.0.1', int(os.environ['RR_UI_PORT']), context=tls, timeout=30)
        self.token = (LOCAL / user).read_text().strip()

    def api(self, path, body=None, content_type='application/json'):
        headers = {'Authorization': 'Bearer ' + self.token}
        if body is not None:
            headers.update({'Content-Type': content_type, 'Idempotency-Key': secrets.token_hex(16)})
        self.conn.request('GET' if body is None else 'POST', '/api/v1/' + path, body, headers)
        response = self.conn.getresponse()
        data = response.read()
        require(response.status == (200 if body is None else 202), f'{path}: HTTP {response.status}')
        return json.loads(data)

    def job(self, path, body, content_type='application/json'):
        start = time.monotonic()
        job = self.api(path, body, content_type)['id']
        while time.monotonic() - start < 660:
            status = self.api('jobs/' + job)['status']
            if status == 'SUCCEEDED':
                return time.monotonic() - start
            require(status in ('PENDING', 'RUNNING'), f'{path}: {status}')
            time.sleep(.1)
        raise TimeoutError(path)

    def reconcile(self, name, period):
        return self.job('runs', json.dumps(dict(snapshotId=name, period=period)).encode())


def seed(admin, name, period):
    payload = snapshot(name, period)
    boundary = secrets.token_hex(16)
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="snapshot"; filename="load.zip"\r\n'
            'Content-Type: application/zip\r\n\r\n').encode() + payload + f'\r\n--{boundary}--\r\n'.encode()
    elapsed = admin.job('imports', body, 'multipart/form-data; boundary=' + boundary)
    # Synthetic pre-approved controller state, only in the disposable load project.
    require(re.fullmatch(r'warm|(?:oct|nov)[0-9]+', name), 'Unknown fixture')
    sql(f"""
        insert into term_approval(tenant,snapshot_id,contract_id,version_id,document,start_offset,quote,actor,reason)
        select tenant,snapshot_id,substring(name from 11 for 5),'V1',name,0,
               split_part(convert_from(content,'UTF8'),chr(10),1),'load-controller','Synthetic load fixture'
        from source_file where tenant='DEMO' and snapshot_id='{name}' and name like 'contracts/%.md';
    """)
    print(name, 'import seconds', round(elapsed, 3), flush=True)
    return round(elapsed, 3)


def percentile(values, p):
    return sorted(values)[math.ceil(len(values) * p / 100) - 1]


def wave(tls, names):
    start = threading.Barrier(USERS + 2, timeout=45)
    done = threading.Event()

    def reader(index):
        client = Client(f'reader{index}', tls)

        def fetch():
            before = time.monotonic()
            page = client.api('findings?period=' + PERIODS[1])
            elapsed = time.monotonic() - before
            require(page['truncated'] and len(page['items']) == 100 and
                    all(item['potential'] == '2500.00' and item['status'] == 'CANDIDATE'
                        for item in page['items']), 'Unexpected findings page')
            return before, elapsed

        fetch()  # establish TLS and verify that the list is populated
        start.wait()
        samples = []
        while not done.is_set():
            samples.append(fetch())
            done.wait(.1)
        return samples

    def reconcile(name, period):
        client = Client('ANALYST', tls)
        start.wait()
        duration = client.reconcile(name, period)
        return time.monotonic(), duration

    simultaneous = False
    with ThreadPoolExecutor(max_workers=USERS + 2) as pool:
        readers = [pool.submit(reader, i) for i in range(USERS)]
        jobs = [pool.submit(reconcile, name, period) for name, period in zip(names, PERIODS)]
        try:
            while not all(job.done() for job in jobs):
                for task in readers + jobs:
                    if task.done():
                        task.result()
                if not simultaneous:
                    simultaneous = sql("select count(*) from api_job where kind='RUN' and status='RUNNING'") == '2'
                time.sleep(.1)
            results = [job.result() for job in jobs]
        finally:
            done.set()
        batches = [task.result() for task in readers]
    require(simultaneous, 'No simultaneous RUNNING jobs observed')
    verify_results(names)
    left = max(end - duration for end, duration in results)
    right = min(end for end, _ in results)
    groups = [[elapsed * 1000 for ts, elapsed in batch if left <= ts <= right] for batch in batches]
    require(all(groups), 'A reader missed the concurrent workload')
    return groups, [duration for _, duration in results], right - left


def verify_results(names):
    require(sql("""
        select c.snapshot_id,count(*),count(distinct c.contract_id) from calculation c
        join finding f on (f.tenant,f.current_revision)=(c.tenant,c.id)
        where c.tenant='DEMO' and c.outcome='CANDIDATE' and c.accepted=101
          and c.expected=152500.00 and c.invoiced=150000.00 and c.gap=2500.00
        group by c.snapshot_id order by c.snapshot_id;
    """).splitlines() == [f'{name}|{CONTRACTS}|{CONTRACTS}' for name in sorted(names)],
        'Unexpected calculations or current findings')


def measure():
    limits = Path('limits.txt').read_text().splitlines()
    require(limits == [f'0-3 {g * 2**30} {g * 2**30}' for g in (6, 5, 5)], 'Unexpected Docker limits')
    info = subprocess.check_output(['docker', 'info', '--format', '{{.Architecture}} {{.MemTotal}}'], text=True)
    arch, memory = info.split()
    tls = local_tls()
    admin = Client('ADMIN', tls)
    warm = seed(admin, 'warm', PERIODS[1])
    Client('ANALYST', tls).reconcile('warm', PERIODS[1])
    batches = []
    times = []
    durations = []
    for i in range(WAVES):
        names = [f'oct{i}', f'nov{i}']
        imports = [seed(admin, name, month) for name, month in zip(names, PERIODS)]
        groups, seconds, overlap = wave(tls, names)
        values = [value for group in groups for value in group]
        times.extend(values)
        durations.extend(seconds)
        batches.append(dict(importSeconds=imports, simultaneousRunning=True,
                            runSeconds=[round(d, 3) for d in seconds],
                            concurrentRequestWindowSeconds=round(overlap, 3),
                            requestsPerUser=list(map(len, groups)), p95Ms=round(percentile(values, 95), 3)))
    names = [f'oct{WAVES}', f'nov{WAVES}']
    for name, month in zip(names, PERIODS):
        seed(admin, name, month)
    ui = json.loads(subprocess.check_output(['node', 'test/load.mjs', str(USERS), *names], cwd='frontend'))
    verify_results(names)
    require(len(ui['refreshMs']) == USERS, 'Missing browser measurements')
    report = dict(browser=ui, scope='synthetic-https', completedUtc=datetime.now(timezone.utc).isoformat(),
                  architecture=arch, dockerMemoryBytes=int(memory), sharedCpus=4, limitsGiB=[6, 5, 5],
                  contractsPerJob=CONTRACTS, eventsPerJob=100 * CONTRACTS, invoicesPerJob=10 * CONTRACTS,
                  warmImportSeconds=warm, periods=PERIODS, waves=batches, maxRunSeconds=round(max(durations), 3),
                  users=USERS, requests=len(times),
                  listMs={f'p{p}': round(percentile(times, p), 3) for p in (50, 95, 99)},
                  withinProposedTargets=max(durations) <= 600 and percentile(times, 95) <= 1000)
    print(json.dumps(report, indent=2))
    (LOCAL / 'load-report.json').write_text(json.dumps(report, indent=2) + '\n')


if __name__ == '__main__':
    project = os.environ.get('RR_UI_PROJECT', '')
    require(re.fullmatch('rr-load-[0-9a-f]{12}', project) and Path.cwd().name.startswith(project + '.'),
            'Run via verify_load.sh in an isolated project')
    {'prepare': prepare, 'measure': measure}[sys.argv[1]]()
