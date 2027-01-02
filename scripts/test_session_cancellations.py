from contextlib import redirect_stdout
from copy import deepcopy
from io import StringIO
import unittest

import paired_transport as transport
import paired_workload as workload
import session_cancellations as trial


def load(label, filename='paired.json'):
    path = trial.ROOT / 'reports/performance-audit' / (label + '-2027-01-02') / filename
    return trial.parse_json(label, trial.privacy_check(label, path.read_bytes()))


class CancellationEvidenceTests(unittest.TestCase):
    def test_registration_control_keeps_the_same_actions_and_changes_only_session_locking(self):
        control = load('group-release', 'unmodified-locking17.json')
        trial.validate(control, 17)
        selected = load('group-release', 'java17.json')
        for key in ('baseCommit', 'fixtures', 'settings', 'host'):
            self.assertEqual(selected[key], control[key])
        self.assertEqual(selected['variants']['A'], control['variants']['A'])
        old, new = (data['variants']['B'] for data in (control, selected))
        self.assertNotEqual(old['coreJarSha256'], new['coreJarSha256'])
        self.assertEqual({trial.SESSION}, {key for key in old['sources']
                                          if old['sources'][key] != new['sources'][key]})

    def test_identical_probes_and_revisions_across_runtimes(self):
        previous = None
        for feature in trial.RUNTIMES:
            data = load('group-release', f'java{feature}.json')
            trial.validate(data, feature)
            self.assertEqual(156, len(data['rows']))
            same = {k: data[k] for k in ('baseCommit', 'probeSha256', 'fixtures', 'variants')}
            if previous is not None:
                self.assertEqual(previous, same)
            previous = same
            with self.assertRaises(ValueError):
                trial.validate(data, 21 if feature == 17 else 17)

    def test_original_uses_its_own_sources_and_the_same_candidate(self):
        for feature in trial.RUNTIMES:
            data = load('group-release', f'original{feature}.json')
            trial.validate(data, feature, initial=True)
            with self.assertRaises(ValueError):
                trial.validate(data, feature)
            pair = load('group-release', f'java{feature}.json')
            for key in ('fixtures', 'probeSha256', 'settings', 'host'):
                self.assertEqual(pair[key], data[key])
            self.assertEqual(pair['variants']['B'], data['variants']['B'])
            self.assertNotEqual(pair['variants']['A']['coreJarSha256'], data['variants']['A']['coreJarSha256'])

    def test_small_bursts_keep_the_same_inputs_and_longer_warmup(self):
        cases = [[n, 1, -1, 16384, 32768] for n in (1, 16, 64, 256)]
        for feature in trial.RUNTIMES:
            paired = load('group-release', f'java{feature}.json')
            data = load('group-release', f'short{feature}.json')
            self.assertEqual({**paired, 'scenarios': cases, 'rows': data['rows']}, data)
            for row, (block, fork, side, case) in zip(data['rows'], trial.schedule(cases), strict=True):
                self.assertEqual((block, fork, side), (row['block'], row['fork'], row['variant']))
                self.assertEqual(case, [row[key] for key in trial.COLUMNS])
                self.assertEqual((case[0], 49152, 0, 0),
                                 (row['actions'], row['replies'], row['completionNs'], row['completionP99Ns']))
                for key in ('caller', 'reset', 'replacement', 'cycle'):
                    self.assertGreater(row[key + 'Ns'], 0)
                    self.assertGreaterEqual(row[key + 'P99Ns'], row[key + 'Ns'])
                for suffix in ('Ns', 'P99Ns'):
                    self.assertLessEqual(max(row['caller' + suffix], row['reset' + suffix]), row['replacement' + suffix])
                    self.assertLessEqual(row['replacement' + suffix], row['cycle' + suffix])
                self.assertGreater(min(row['cpuNs'], row['allocatedBytes']), 0)

    def test_incomplete_release_or_impossible_timing_fails(self):
        data = load('group-release', 'java17.json')
        for key, value in [('actions', 0), ('stride', 0), ('completionNs', 1), ('replies', 4096), ('cycleNs', 0), ('cpuNs', True),
                           ('callerP99Ns', 1), ('resetP99Ns', 2**62), ('replacementNs', 1)]:
            with self.subTest(key=key):
                damaged = deepcopy(data)
                damaged['rows'][0][key] = value
                with self.assertRaises(ValueError):
                    trial.validate(damaged, 17)
        other = deepcopy(data)
        other['variants']['B']['sources'].pop(trial.SOURCE + 'CancellationActions.java')
        with self.assertRaises(ValueError):
            trial.validate(other, 17)
        data['rows'].pop()
        with self.assertRaises(ValueError):
            trial.validate(data, 17)

    def test_socket_and_jmh_controls_use_the_same_runtime_pair(self):
        baseline = load('group-release', 'java17.json')
        socket = load('callback-reset')
        self.assertEqual('callback-reset', socket['workload'])
        with redirect_stdout(StringIO()):
            transport.summarize(socket)
        original = load('callback-base')
        with redirect_stdout(StringIO()):
            transport.summarize(original)
        self.assertEqual('callback-base', original['workload'])
        self.assertEqual(socket['hashes']['fixture'], original['hashes']['fixture'])
        self.assertEqual(socket['compiled'], original['compiled'])
        self.assertEqual(socket['hashes']['B'][transport.SERVER], original['hashes']['B'][transport.SERVER])
        self.assertNotEqual(socket['hashes']['A'][transport.SERVER], original['hashes']['A'][transport.SERVER])
        self.assertEqual(load('group-release', 'original17.json')['variants']['A']['sources'][trial.SESSION],
                         original['hashes']['A'][trial.SESSION])
        self.assertEqual(96, len(socket['rows']))
        self.assertEqual({2}, {r['responses'] for r in socket['rows']})
        for name in ('group-emission', 'group-retire', 'group-cycle'):
            report = load(name)
            self.assertEqual(name, report['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(report)
            self.assertEqual(baseline['probeSha256'], report['hashes']['probe'])
            for side in 'AB':
                jar = report['hashes']['variants'][side]
                self.assertEqual(socket['hashes'][side][transport.SERVER], jar['jar'])
                files = baseline['variants'][side]['sources']
                for source in [jar['sources'], socket['hashes'][side]]:
                    self.assertEqual(files[trial.SESSION], source[trial.SESSION])
                    if side == 'B':
                        actions = trial.SOURCE + 'CancellationActions.java'
                        self.assertEqual(files[actions], source[actions])
