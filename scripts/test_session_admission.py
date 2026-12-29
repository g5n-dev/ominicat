"""Failure controls for fixed-work, paired admission measurements."""
from contextlib import redirect_stdout
from io import StringIO
import unittest

import session_admission as probe


def synthetic_pairs():
    rows = []
    for block, fork, side, (writers, capacity, warmup, count) in probe.schedule():
        n = writers * count
        rows.append(dict(block=block, fork=fork, variant=side, writers=writers, capacity=capacity,
                         warmup=warmup * writers, frames=n, elapsedNs=n * (block if side == 'A' else 1),
                         processCpuNs=n, allocatedBytes=n, p50Ns=1, p99Ns=2))
    variants = {side: {'PipelineSession.java': side.lower() * 64, 'coreJarSha256': side.lower() * 64}
                for side in 'AB'}
    return dict(baseCommit='a' * 40, probeSha256='b' * 64, fixtureSourceSha256='c' * 64,
                variants=variants, host={'jvm': ['openjdk version "17.0.21"']}, settings=probe.SETTINGS,
                entry=probe.ENTRY, columns=probe.COLUMNS, scenarios=probe.SCENARIOS, blocks=3,
                forkOrder=probe.ORDER, rows=rows)


class AdmissionEvidenceTest(unittest.TestCase):
    def test_published_pairs_reproduce_from_all_forks(self):
        path = probe.ROOT / 'reports/performance-audit/session-admission-2026-12-29/paired.json'
        data = probe.parse_json(path.name, probe.privacy_check(path.name, path.read_bytes()))
        output = StringIO()
        with redirect_stdout(output):
            probe.summarize(data)
        self.assertIn('(384, 1): speedup 109.61x [96.24, 124.18]', output.getvalue())
        self.assertIn('(1, 64): speedup 1.35x [1.20, 1.58]', output.getvalue())
        controls = path.with_name('controls.json')
        normal = probe.parse_json(controls.name, probe.privacy_check(controls.name, controls.read_bytes()))
        for key in ('variants', 'probeSha256', 'settings', 'baseCommit', 'host'):
            self.assertEqual(data[key], normal[key])
        self.assertEqual('ABBABAAB', ''.join(row['side'] for row in normal['rows']))
        for row in normal['rows']:
            self.assertEqual(25_100_000, row['load']['processedIncludingWarmup'])
            self.assertEqual(0, row['load']['rejected'])
            for mode in ('roundTrip', 'dispatch'):
                self.assertEqual(5, len(row[mode]['samples']))
                self.assertAlmostEqual(row[mode]['score'], sum(row[mode]['samples']) / 5)

    def test_block_ratios_use_all_six_scenarios(self):
        output = StringIO()
        with redirect_stdout(output):
            probe.summarize(synthetic_pairs())
        self.assertEqual(6, output.getvalue().count('speedup 2.00x [1.00, 3.00]'))

    def test_rejects_missing_reordered_and_failed_work(self):
        for corrupt in [lambda d: d['rows'].pop(), lambda d: d['rows'].reverse(),
                        lambda d: d['rows'][3].update(frames=10),
                        lambda d: d['rows'][0].update(allocatedBytes=-1),
                        lambda d: d['rows'][1].update(p99Ns=0),
                        lambda d: d.update(probeSha256='invalid'),
                        lambda d: d.update(settings=['-Xmx1g'])]:
            with self.subTest(corrupt=corrupt):
                data = synthetic_pairs()
                corrupt(data)
                with self.assertRaises(ValueError):
                    probe.summarize(data)
