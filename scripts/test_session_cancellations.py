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
            for folder, full, short, options in (
                    ('group-release', 'java', 'short', {}),
                    ('action-order', 'java', 'short', dict(actions=True)),
                    ('action-order', 'original', 'initial-small', dict(initial=True))):
                with self.subTest(java=feature, folder=folder, baseline=full):
                    paired = load(folder, f'{full}{feature}.json')
                    data = load(folder, f'{short}{feature}.json')
                    self.assertEqual({**paired, 'scenarios': cases, 'rows': data['rows']}, data)
                    trial.validate(data, feature, small=True, **options)
                    with self.assertRaises(ValueError):
                        trial.validate(data, feature, **options)
                    with self.assertRaises(ValueError):
                        trial.validate(paired, feature, small=True, **options)
                    for field in ('actions', 'replies', 'cycleP99Ns'):
                        altered = deepcopy(data)
                        altered['rows'][-1][field] = 0
                        with self.assertRaises(ValueError):
                            trial.validate(altered, feature, small=True, **options)

    def test_rolling_slots_and_reset_comparisons_share_the_same_table(self):
        socket = load('action-recovery')
        with redirect_stdout(StringIO()):
            transport.summarize(socket)
        self.assertEqual(84, len(socket['rows']))
        self.assertEqual({transport.SERVER, trial.SOURCE + 'CancellationActions.java'},
                         {p for p, value in socket['hashes']['A'].items() if socket['hashes']['B'][p] != value})
        direct = load('action-slots')
        retire = load('action-retire')
        with redirect_stdout(StringIO()):
            for data in (direct, retire):
                workload.summarize(data)
        for feature in trial.RUNTIMES:
            pair = load('action-order', f'java{feature}.json')
            original = load('action-order', f'original{feature}.json')
            trial.validate(pair, feature, actions=True)
            trial.validate(original, feature, initial=True)
            self.assertEqual(pair['variants']['B'], original['variants']['B'])
            with self.assertRaises(ValueError):
                trial.validate(pair, feature)
            for sample in (pair, original):
                self.assertEqual(sample['probeSha256'], direct['hashes']['probe'])
            for side in 'AB':
                sources = pair['variants'][side]['sources']
                server = socket['hashes'][side]
                for key in (trial.SESSION, trial.SOURCE + 'CancellationActions.java'):
                    self.assertEqual(sources[key], server[key])
                for jmh in (direct, retire):
                    self.assertEqual(pair['probeSha256'], jmh['hashes']['probe'])
                    distribution = jmh['hashes']['variants'][side]
                    self.assertEqual(server[transport.SERVER], distribution['jar'])
                    self.assertTrue(distribution['sources'].items() <= server.items())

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
