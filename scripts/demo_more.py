"""Extra synthetic cases for the running local UI. Run via ui.sh demo-more."""
import csv
import hashlib
import http.client
import io
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys

LOCAL = Path('.rr-local')
SNAPSHOT = 'DEMO-MORE-2026-11'
QUANTITIES = {'DEMO-J': 120, 'DEMO-K': 135, 'DEMO-L': 110, 'DEMO-M': 104}
QUOTE = ('Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок. '
         'Каждая принятая заявка сверх лимита оплачивается по 2500.00 RUB.')


def generate(root):
    (root / 'contracts').mkdir(parents=True, exist_ok=True)
    template = Path('fixtures/contracts/C-A.md').read_text(encoding='utf-8')
    if template.count(QUOTE) != 1:
        raise ValueError('Изменился исходный тариф C-A')
    files = {}
    for name in QUANTITIES:
        path = f'contracts/{name}.md'
        files[path] = template.replace('C-A', name).encode()
    for table in ('contracts', 'coverage', 'service_events', 'invoices', 'payments'):
        path = table + '.csv'
        with (Path('fixtures') / path).open(encoding='utf-8', newline='') as src:
            reader = csv.DictReader(src)
            key = 'invoice_id' if table == 'payments' else 'contract_id'
            original = next(row for row in reader if row[key] == ('I-A' if table == 'payments' else 'C-A'))
        with io.StringIO(newline='') as dst:
            writer = csv.DictWriter(dst, original.keys())
            writer.writeheader()
            for name, quantity in QUANTITIES.items():
                row = {k: v.replace('C-A', name) for k, v in original.items()}
                for field, prefix in [('invoice_id', 'I'), ('payment_id', 'P'), ('event_id', 'S')]:
                    if field in row:
                        row[field] = f'{prefix}-{name}'
                if table == 'service_events':
                    row['quantity'] = quantity
                writer.writerow(row)
            files[path] = dst.getvalue().encode()
    for path, data in files.items():
        (root / path).write_bytes(data)
    manifest = dict(schema_version='0.1', snapshot_id=SNAPSHOT, synthetic=True, tenant='DEMO',
                    period='2026-11', as_of='2026-12-15',
                    files={k: hashlib.sha256(v).hexdigest() for k, v in files.items()})
    (root / 'manifest.json').write_text(json.dumps(manifest, sort_keys=True), encoding='utf-8')


def local_tls():
    password = next(line.split('=', 1)[1] for line in (LOCAL / 'demo.env').read_text().splitlines()
                    if line.startswith('RR_TLS_PASSWORD='))
    cert = subprocess.check_output(['openssl', 'pkcs12', '-in', str(LOCAL / 'server.p12'),
                                    '-nokeys', '-passin', 'stdin'], input=password + '\n', text=True)
    return ssl.create_default_context(cadata=cert[cert.index('-----BEGIN CERTIFICATE-----'):])


def main(compose):
    tls = local_tls()

    def api(path, body=None):
        role = 'CONTROLLER' if body else 'ANALYST'
        headers = {'Authorization': 'Bearer ' + (LOCAL / role).read_text().strip(),
                   'Content-Type': 'application/json'}
        conn = http.client.HTTPSConnection('127.0.0.1', int(os.getenv('RR_UI_PORT', '8443')),
                                           context=tls, timeout=30)
        try:
            conn.request('POST' if body else 'GET', '/api/v1/' + path,
                         json.dumps(body) if body else None, headers)
            response = conn.getresponse()
            result = json.load(response)
            if response.status != 200:
                raise RuntimeError(response.status, result)
            return result
        finally:
            conn.close()

    def findings():
        page = api('findings?period=2026-11')
        if page['truncated']:
            raise RuntimeError('Нужен полный список находок')
        return {f['contractId']: f for f in page['items']}

    before = findings()
    present = QUANTITIES.keys() & before.keys()
    if present:
        if present != QUANTITIES.keys():
            raise RuntimeError('Часть договоров уже существует. Загрузка отменена.')
        print('Демо-дела уже есть. Решения сохранены.')
        return

    root = LOCAL / 'demo-more'
    generate(root)

    def cli(role, *args):
        return subprocess.run([*compose, 'run', '--rm', '--no-deps', '-T',
                               '-v', f'{root.resolve()}:/batch:ro', '-e', 'RR_TENANT=DEMO',
                               '-e', 'RR_ACTOR=fixture-' + role, '-e', 'RR_ROLE=' + role,
                               '-e', 'LOGGING_LEVEL_ROOT=OFF', 'web', *args],
                              capture_output=True, text=True, check=True)

    cli('ADMIN', 'import', '/batch')
    for name in QUANTITIES:
        try:
            cli('CONTROLLER', 'approve', SNAPSHOT, name, name + '-V1', QUOTE,
                'Синтетический тариф для демонстрации')
        except subprocess.CalledProcessError as error:
            if error.returncode != 2 or 'ALREADY_APPROVED@0' not in error.stderr.splitlines():
                raise
    cli('ANALYST', 'run', SNAPSHOT)
    current = findings()
    for name in QUANTITIES:
        if current[name]['status'] != 'CANDIDATE' or current[name]['rowVersion'] != 0:
            raise RuntimeError('Ожидалось новое дело', name)
    for name, decision, amount in [('DEMO-L', 'CONFIRM', '25000.00'), ('DEMO-M', 'REJECT', '0.00')]:
        api('findings/' + current[name]['id'] + '/review',
            dict(expectedVersion=0, decision=decision, confirmedAmount=amount,
                 reason='Учебное решение тестового контролёра по ' + name))
    after = findings()
    if any(after.get(name) != item for name, item in before.items()):
        raise RuntimeError('Изменились ранее существовавшие дела')
    for name, expected in zip(QUANTITIES, ['CANDIDATE', 'CANDIDATE', 'CONFIRMED', 'REJECTED']):
        item = after[name]
        if item['status'] != expected:
            raise RuntimeError(name, item['status'])
        print(name, expected, item['potential'], item['id'], item['revisionId'])
    print(api('dashboard?period=2026-11'))


if __name__ == '__main__':
    try:
        main(sys.argv[1:])
    except subprocess.CalledProcessError as exc:
        sys.exit(exc.stderr or str(exc))
