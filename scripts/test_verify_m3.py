import unittest

from verify_m3 import digest, distribution, rate, summarize


class EvaluationReportTest(unittest.TestCase):
    def setUp(self):
        self.data = dict(manifestHash=digest('fixtures/manifest.json'),
                         investigationPrompt=digest('prompts/investigate.md'),
                         extractionModel='fixture-v1', investigationModel='fixture-investigation-v1',
                         outOfScope='DENIED', rejectedChanges=['amount','action','duplicate','foreign','missing'],
                         examples=['E01','E02','E03','E04','E05','E06'],
                         golden=8, exact=7, spans=42, abstentions=9, references=9,
                         expected=['C-A', 'C-E'], found=['C-E', 'C-A'],
                         extractionNs=list(range(1,9)), investigationNs=[2,1], units=[4000,3000])

    def test_denominators_and_intervals(self):
        self.assertIsNone(rate(0, 0))
        self.assertEqual(0, rate(0, 1)['percent'])
        self.assertEqual([34.24, 100], rate(2, 2)['wilson95'])
        self.assertEqual(75, rate(3, 4)['percent'])

    def test_nearest_rank(self):
        self.assertIsNone(distribution([]))
        self.assertEqual(dict(n=2, p50=3000, p95=4000), summarize(self.data)['mockUnits'])
        self.assertEqual(dict(n=20, p50=10, p95=19), distribution(range(20, 0, -1)))

    def test_fail_closed(self):
        for key, value in [('outOfScope', 'OK'), ('rejectedChanges', []), ('examples', []), ('found', ['C-A','C-F']), ('exact', 6),
                           ('references', 8), ('units', [1,12001]), ('investigationNs', [1,60_000_000_000]),
                           ('investigationPrompt', 'wrong'), ('manifestHash', 'wrong')]:
            with self.subTest(key=key), self.assertRaises(ValueError):
                summarize({**self.data, key: value})


if __name__ == '__main__':
    unittest.main()
