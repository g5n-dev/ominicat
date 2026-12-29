"""Completeness controls for deployed workload measurements."""
from contextlib import redirect_stdout
import copy
from io import StringIO
import unittest

import paired_workload as workload


class PairedWorkloadTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = workload.ROOT / 'reports/performance-audit/body-read-2026-12-29/paired.json'
        cls.body = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))

    def test_complete_three_way_crossover(self):
        rows = self.body['rows']
        self.assertEqual('ABCCBABCAACBCABBAC', ''.join(row['variant'] for row in rows))
        output = StringIO()
        with redirect_stdout(output):
            workload.summarize(self.body)
        self.assertEqual(6, len(output.getvalue().splitlines()))

    def test_reset_includes_sparse_dense_overflow_and_commit_controls(self):
        path = workload.ROOT / 'reports/performance-audit/transcript-reset-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('reset', data['workload'])
        self.assertEqual('ABBABAABABBA', ''.join(row['variant'] for row in data['rows']))
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'256-0', '256-1', '10000-0', '10000-1', '10000-8', '10000-33',
                              '10000-100', '10000-101', '10000-2048', '256-256', 'commit'}, row['cases'].keys())

    def test_rejects_missing_cases_or_mixed_runs(self):
        for mutate in [lambda d: d['rows'].pop(),
                       lambda d: d['rows'][2].update(variant='B'),
                       lambda d: d['rows'][2]['cases'].pop('4096'),
                       lambda d: d['rows'][0]['cases']['64']['ns'].pop(),
                       lambda d: d['rows'][0]['cases']['64'].update(bytes=[-1] * 5),
                       lambda d: d['hashes']['variants']['B'].update(jar=d['hashes']['variants']['A']['jar']),
                       lambda d: d['hashes']['variants']['A'].update(sources={}),
                       lambda d: d.update(heap=['-Xms128m', '-Xmx128m'])]:
            with self.subTest(mutate=mutate):
                data = copy.deepcopy(self.body)
                mutate(data)
                with self.assertRaises(ValueError):
                    workload.summarize(data)
