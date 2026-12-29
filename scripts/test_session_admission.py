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
