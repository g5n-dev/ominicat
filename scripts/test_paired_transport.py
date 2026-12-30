import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_transport as trial


class TransportEvidenceTest(unittest.TestCase):
    def test_saved_exchanges_require_all_samples_and_both_sources(self):
        archives = {'assembly': 'session-assembly-2026-12-29',
                    'drain-late': 'drain-completion-2026-12-30',
                    'startup': 'session-initialization-2026-12-30'}
        for workload, label in archives.items():
            path = trial.ROOT / f'reports/performance-audit/{label}/paired.json'
            data = trial.parse_json(label, trial.privacy_check(label, path.read_bytes()))
            self.assertEqual(workload, data['workload'])
            with redirect_stdout(StringIO()):
                trial.summarize(data)
            for mutate in (lambda d: d['rows'].pop(),
                           lambda d: d['hashes']['B'].pop(trial.SERVER),
                           lambda d: d['compiled'].clear(),
                           lambda d: d['rows'][0].update(samples=1),
                           lambda d: d['rows'][0].update(allocatedBytes=0),
                           lambda d: d['rows'][0]['first'].update(p99Ns=0),
                           lambda d: d['rows'][0]['complete'].update(maxNs=1)):
                variant = copy.deepcopy(data)
                mutate(variant)
                with self.assertRaises(ValueError):
                    trial.summarize(variant)

    def test_drain_recheck_holds_settings_and_all_artifacts_constant(self):
        def matrix(suffix):
            folder = trial.ROOT / 'reports/performance-audit' / f'drain-completion{suffix}-2026-12-30'
            path = folder / 'paired.json'
            data = trial.parse_json(path.name, trial.privacy_check(path.name, path.read_bytes()))
            with redirect_stdout(StringIO()):
                trial.summarize(data)
            self.assertEqual('drain-late', data['workload'])
            data.pop('rows')
            return data

        self.assertEqual(matrix(''), matrix('-repeat'))
