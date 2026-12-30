import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_transport as trial


class TransportEvidenceTest(unittest.TestCase):
    def test_saved_exchanges_require_all_samples_and_both_sources(self):
        archives = {'assembly': 'session-assembly-2026-12-29',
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
