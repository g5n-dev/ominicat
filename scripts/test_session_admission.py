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
    def test_virtual_threads_require_matching_flags_banner_and_requested_runtime(self):
        with self.assertRaises(ValueError):
            probe.settings(19)
        for feature in (21, 25):
            data = synthetic_pairs()
            data['host']['jvm'] = [f'openjdk version "{feature}.0.1"']
            with self.assertRaises(ValueError):
                probe.summarize(data)
            with self.assertRaises(ValueError):
                probe.summarize(data, feature)
            data['settings'] = [*probe.SETTINGS, f'-Dominicat.admission.java={feature}']
            with redirect_stdout(StringIO()):
                probe.summarize(data, feature)
            with self.assertRaises(ValueError):
                probe.summarize(data)
            data['host']['jvm'] = ['openjdk version "17.0.21"']
            with self.assertRaises(ValueError):
                probe.summarize(data, feature)

    def test_one_slot_handoff_replays_use_the_same_candidate_and_probe(self):
        folder = probe.ROOT / 'reports/performance-audit/worker-handoff-2026-12-30'

        def read(name, java, cases=probe.SCENARIOS):
            data = probe.parse_json(name, probe.privacy_check(name, (folder / name).read_bytes()))
            with redirect_stdout(StringIO()):
                probe.summarize(data, java, cases=cases)
            return data

        fixed = read('java17.json', 17)
        for java in (17, 21):
            for matrix in [read(f'java{java}.json', java), read(f'long{java}.json', java, probe.HANDOFF)]:
                for key in ('baseCommit', 'probeSha256', 'fixtureSourceSha256', 'variants'):
                    self.assertEqual(fixed[key], matrix[key])
        cumulative = read('combined21.json', 21)
        earlier = read('../session-input-2026-12-30/dispatch21.json', 21)
        for key in ('baseCommit', 'scenarios', 'fixtureSourceSha256', 'settings'):
            self.assertEqual(earlier[key], cumulative[key])
        self.assertEqual(earlier['variants']['A'], cumulative['variants']['A'])
        self.assertEqual(fixed['probeSha256'], cumulative['probeSha256'])
        self.assertEqual(fixed['variants']['B'], cumulative['variants']['B'])
        long = read('long21.json', 21, probe.HANDOFF)
        with self.assertRaises(ValueError):
            probe.summarize(long, 21, cases=probe.SUSTAINED)
        long['rows'].pop()
        with self.assertRaisesRegex(ValueError, 'expected all 36 forks'):
            probe.summarize(long, 21, cases=probe.HANDOFF)

    def test_worker_comparisons_use_identical_builds_across_runtimes(self):
        root = probe.ROOT / 'reports/performance-audit'

        def read(path, feature, cases=probe.SCENARIOS):
            data = probe.parse_json(path.name, probe.privacy_check(path.name, path.read_bytes()))
            with redirect_stdout(StringIO()):
                probe.summarize(data, feature, cases=cases)
            return data

        original = read(root / 'session-routing-2026-12-30/admission.json', 17)
        current = [read(root / f'worker-waits-2026-12-30/java{feature}.json', feature) for feature in (17, 21)]
        for key in ('baseCommit', 'variants', 'entry', 'blocks', 'forkOrder', 'scenarios', 'columns'):
            for replay in current:
                self.assertEqual(original[key], replay[key])
        for key in ('fixtureSourceSha256', 'probeSha256'):
            self.assertEqual(current[0][key], current[1][key])
        for key in ('cpu', 'processors', 'os', 'arch'):
            self.assertEqual(current[0]['host'][key], current[1]['host'][key])
        for feature, paired in zip((17, 21), current, strict=True):
            longer = read(root / f'worker-waits-2026-12-30/long{feature}.json', feature, probe.SUSTAINED)
            for key in ('baseCommit', 'host', 'settings', 'entry', 'columns', 'variants', 'probeSha256',
                        'fixtureSourceSha256', 'blocks', 'forkOrder'):
                self.assertEqual(paired[key], longer[key])

    def test_inbox_comparison_shares_code_with_the_routing_control(self):
        folder = probe.ROOT / 'reports/performance-audit/session-input-2026-12-30'

        def read(name):
            return probe.parse_json(name, probe.privacy_check(name, (folder / name).read_bytes()))

        timed = read('admission.json')
        control = read('paired.json')
        with redirect_stdout(StringIO()):
            probe.summarize(timed)
        self.assertEqual('inbox', control['workload'])
        self.assertEqual(timed['probeSha256'], control['hashes']['probe'])
        for side in 'AB':
            self.assertEqual(timed['variants'][side]['PipelineSession.java'],
                             control['hashes']['variants'][side]['sources'][probe.SESSION])

        virtual = read('inbox21.json')
        cumulative = read('dispatch21.json')
        original = folder.parent / 'worker-waits-2026-12-30/java21.json'
        earlier = probe.parse_json('java21.json', probe.privacy_check('java21.json', original.read_bytes()))
        with redirect_stdout(StringIO()):
            probe.summarize(virtual, 21)
            probe.summarize(cumulative, 21)
        for data in (virtual, cumulative):
            for key in ('probeSha256', 'fixtureSourceSha256', 'scenarios', 'blocks', 'forkOrder'):
                self.assertEqual(timed[key], data[key])
            self.assertEqual(timed['variants']['B'], data['variants']['B'])
        self.assertEqual(timed['variants']['A'], virtual['variants']['A'])
        self.assertEqual(earlier['variants']['A'], cumulative['variants']['A'])
        self.assertEqual(earlier['fixtureSourceSha256'], cumulative['fixtureSourceSha256'])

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
