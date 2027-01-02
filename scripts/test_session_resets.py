import contextlib
from copy import deepcopy
import io
import unittest

import session_resets as trial


class BacklogChecks(unittest.TestCase):
    def load(self, feature, prefix='java'):
        path = trial.ROOT / 'reports/performance-audit/session-reset-2027-01-02' / f'{prefix}{feature}.json'
        return trial.parse_json('reset', trial.privacy_check('reset', path.read_bytes()))

    def test_paired_full_queues_and_all_runtime_versions(self):
        reference = None
        for feature in trial.RUNTIMES:
            report = self.load(feature)
            with contextlib.redirect_stdout(io.StringIO()):
                trial.summarize(report, feature)
            self.assertEqual(72, len(report['rows']))
            hashes = [report[key] for key in ('baseCommit', 'probeSha256', 'variants', 'fixtures')]
            if reference is None:
                reference = hashes
            self.assertEqual(reference, hashes)
            wrong = 21 if feature == 17 else 17
            with self.assertRaises(ValueError):
                trial.validate(report, wrong)

    def test_non_interrupt_bursts_keep_the_same_queue_revisions(self):
        import paired_workload as workload
        report = self.load(17)
        path = trial.ROOT / 'reports/performance-audit/session-reset-2027-01-02/paired.json'
        data = trial.parse_json('burst', trial.privacy_check('burst', path.read_bytes()))
        self.assertEqual('session-reset', data['workload'])
        with contextlib.redirect_stdout(io.StringIO()):
            workload.summarize(data)
        self.assertEqual(report['probeSha256'], data['hashes']['probe'])
        for side in 'AB':
            hashes = data['hashes']['variants'][side]['sources']
            self.assertIn(trial.SOURCE + 'SessionQueue.java', hashes)
            for name, expected in report['variants'][side]['sources'].items():
                self.assertEqual(expected, hashes[name])

    def test_contiguous_array_trial_uses_the_same_baseline_and_probes(self):
        for feature in trial.RUNTIMES:
            final = self.load(feature)
            rejected = self.load(feature, 'contiguous/java')
            trial.validate(rejected, feature)
            for name in ('baseCommit', 'fixtures', 'settings', 'host'):
                self.assertEqual(final[name], rejected[name])
            self.assertEqual(final['variants']['A'], rejected['variants']['A'])
            self.assertNotEqual(final['variants']['B'], rejected['variants']['B'])

    def test_initial_sessions_are_a_separate_comparison(self):
        for feature in trial.RUNTIMES:
            report = self.load(feature, 'initial')
            trial.validate(report, feature, initial=True)
            incremental = self.load(feature)
            for key in ('probeSha256', 'fixtures', 'host', 'settings'):
                self.assertEqual(incremental[key], report[key])
            self.assertEqual(incremental['variants']['B'], report['variants']['B'])
            with self.assertRaises(ValueError):
                trial.validate(report, feature)
            with self.assertRaises(ValueError):
                trial.validate(incremental, feature, initial=True)
            bad = deepcopy(report)
            del bad['variants']['A']['sources'][trial.SOURCE + 'Pipeline.java']
            with self.assertRaises(ValueError):
                trial.validate(bad, feature, initial=True)

    def test_clock_boundaries_and_accounting(self):
        report = self.load(17)
        for field, value in [('fenceNs', 0), ('replacementNs', 1), ('cycleP99Ns', 1),
                             ('cpuNs', True), ('allocatedBytes', -1), ('variant', 'B'), ('count', 1)]:
            bad = deepcopy(report)
            bad['rows'][0][field] = value
            with self.assertRaises(ValueError):
                trial.validate(bad, 17)
        for action in [lambda r: r['rows'].pop(), lambda r: r['rows'].reverse(),
                       lambda r: r['scenarios'].pop(), lambda r: r['fixtures'].pop(trial.PROBES[0]),
                       lambda r: r['variants']['B'].update(r['variants']['A'])]:
            bad = deepcopy(report)
            action(bad)
            with self.assertRaises(ValueError):
                trial.validate(bad, 17)
