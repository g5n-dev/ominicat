"""Check both session creation paths against identical kernel revisions."""
from contextlib import redirect_stdout
from copy import deepcopy
import io
import itertools
import unittest

import paired_session_setup as launch


class LaunchEvidenceTest(unittest.TestCase):
    folder = launch.w.ROOT / 'reports/performance-audit/session-launch-2027-01-02'

    def test_held_references_after_join(self):
        data = launch.read(self.folder / 'retention.json')
        paired = launch.read(self.folder / 'build17.json')
        self.assertEqual(paired['baseCommit'], data['baseline'])
        self.assertEqual('fbfa5b05087ab76dcefd14d76c42aabc631a9540', data['initial'])
        self.assertRegex(data['testSha256'], '^[0-9a-f]{64}$')
        self.assertEqual((128, 64), (data['heapMiB'], data['groupSize']))
        for key in ('jars', 'sessionSource'):
            self.assertEqual(set('OAB'), set(data[key]))
            self.assertEqual(3, len(set(data[key].values())))
            self.assertRegex(data[key]['O'], '^[0-9a-f]{64}$')
        for side, build in paired['hashes']['variants'].items():
            self.assertEqual(build['jar'], data['jars'][side])
            self.assertEqual(build['sources'][launch.LAUNCH['source']], data['sessionSource'][side])

        cases = itertools.product((17, 21, 25), (True, False), 'OAB', (False, True), ('session', 'thread'))
        expected = [case for case in cases if case[2] != 'O' or not case[3]]
        self.assertEqual(60, len(data['rows']))
        for (java, tracking, side, deferred, held), row in zip(expected, data['rows'], strict=True):
            retained = side != 'B' and (java > 17 or side == 'O' and held == 'session')
            pipeline = 64 if retained and not deferred else 0
            self.assertEqual(dict(java=java, tracking=tracking, side=side, deferred=deferred, held=held,
                                  output=64 if retained else 0, stage=pipeline, pipeline=pipeline,
                                  session=64 if retained or held == 'session' else 0), row)

    def test_construction_and_deferred_start_use_the_same_distributions(self):
        reference = None
        for feature in (17, 21, 25):
            paired = []
            for mode in ('build', 'deferred'):
                data = launch.read(self.folder / f'{mode}{feature}.json')
                with redirect_stdout(io.StringIO()):
                    launch.summarize(data, None, mode=mode, feature=feature)
                signature = [data[k] for k in ('baseCommit', 'hashes', 'runner', 'heap')]
                if reference is None:
                    reference = signature
                self.assertEqual(reference, signature)
                paired.append(data['host'])
                self.assertEqual(12, len(data['rows']))
            self.assertEqual(*paired)

    def test_missing_join_and_changed_kernel_are_rejected(self):
        source = launch.read(self.folder / 'deferred21.json')
        for mistake in ('runtime', 'mode', 'joined', 'order', 'source', 'digest'):
            data = deepcopy(source)
            row = data['rows'][0]
            if mistake == 'joined':
                row['samples'][0]['joinedNs'] = 1
            elif mistake == 'source':
                del data['hashes']['variants']['B']['sources'][launch.LAUNCH['source']]
            elif mistake == 'digest':
                data['hashes']['probe'] = 'bogus'
            elif mistake == 'order':
                row['side'] = 'B'
            with self.subTest(mistake), self.assertRaises(ValueError):
                launch.summarize(data, None, mode='build' if mistake == 'mode' else 'deferred',
                                 feature=17 if mistake == 'runtime' else 21)
