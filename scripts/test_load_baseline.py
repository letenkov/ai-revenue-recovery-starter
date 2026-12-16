import csv
import hashlib
import io
import json
import unittest
import zipfile

from load_baseline import percentile, snapshot


class LoadFixtureTest(unittest.TestCase):
    def test_synthetic_dataset(self):
        payload = snapshot('oct', '2026-10', 2)
        self.assertEqual(payload, snapshot('oct', '2026-10', 2))
        with zipfile.ZipFile(io.BytesIO(payload)) as archive:
            manifest = json.loads(archive.read('manifest.json'))
            self.assertTrue(manifest['synthetic'])
            self.assertEqual(set(archive.namelist()), {'manifest.json', *manifest['files']})
            for name, digest in manifest['files'].items():
                self.assertEqual(hashlib.sha256(archive.read(name)).hexdigest(), digest)

            def rows(name):
                return list(csv.DictReader(io.StringIO(archive.read(name + '.csv').decode())))

            self.assertEqual(len(rows('contracts')), 2)
            for contract in rows('contracts'):
                cid = contract['contract_id']
                self.assertIn(contract['document_ref'], manifest['files'])
                events = [r for r in rows('service_events') if r['contract_id'] == cid]
                self.assertEqual(len(events), 100)
                self.assertEqual(sum(int(r['quantity']) for r in events), 101)
                bills = [r for r in rows('invoices') if r['contract_id'] == cid]
                self.assertEqual(len(bills), 10)
                self.assertTrue(all(r['amount'] == '15000.00' and r['period'] == '2026-10' for r in bills))

    def test_nearest_rank(self):
        self.assertEqual(percentile(list(range(100, 0, -1)), 95), 95)
        self.assertEqual(percentile([3, 5, 1], 95), 5)


if __name__ == '__main__':
    unittest.main()
