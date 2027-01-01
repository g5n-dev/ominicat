import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_transport as trial


class TransportEvidenceTest(unittest.TestCase):
    def test_saved_exchanges_require_all_samples_and_both_sources(self):
        archives = {'assembly': 'session-assembly-2026-12-29',
                    'drain-late': 'drain-completion-2026-12-30',
                    'reset-limit': 'reset-deadline-2026-12-30',
                    'wildcard': 'wildcard-port-2026-12-30',
                    'startup': 'session-initialization-2026-12-30',
                    'assets': 'studio-assets-2026-12-30', 'flush': 'transport-flush-2027-01-01',
                    'speech-pcm': 'synthesis-frames-2027-01-01',
                    'runtime-view': 'runtime-snapshot-2027-01-01'}
        for workload, label in archives.items():
            path = trial.ROOT / f'reports/performance-audit/{label}/paired.json'
            data = trial.parse_json(label, trial.privacy_check(label, path.read_bytes()))
            self.assertEqual(workload, data['workload'])
            with redirect_stdout(StringIO()):
                trial.summarize(data)
            for mutate in (lambda d: d['rows'].pop(),
                           lambda d: d['hashes'].get('B', d['hashes'].get('runtime')).pop(trial.SERVER),
                           lambda d: d['compiled'].clear(),
                           lambda d: d['rows'][0].update(samples=1),
                           lambda d: d['rows'][0].update(allocatedBytes=0),
                           lambda d: d['rows'][0]['first'].update(p99Ns=0),
                           lambda d: d['rows'][0]['complete'].update(maxNs=1)):
                variant = copy.deepcopy(data)
                mutate(variant)
                with self.assertRaises(ValueError):
                    trial.summarize(variant)

    def matrix_metadata(self, label, workload='drain-late'):
        path = trial.ROOT / 'reports/performance-audit' / (label + '-2026-12-30') / 'paired.json'
        data = trial.parse_json(path.name, trial.privacy_check(path.name, path.read_bytes()))
        with redirect_stdout(StringIO()):
            trial.summarize(data)
        self.assertEqual(workload, data['workload'])
        data.pop('rows')
        return data

    def test_close_rechecks_hold_settings_and_all_artifacts_constant(self):
        for label in ('drain-completion', 'inbound-idle', 'inbound-idle-tail', 'ordered-idle', 'ordered-idle-tail'):
            with self.subTest(label=label):
                name = 'idle-tail' if label.endswith('-tail') else 'drain-late'
                self.assertEqual(self.matrix_metadata(label, name), self.matrix_metadata(label + '-repeat', name))

    def test_idle_trials_share_the_baseline_and_hold_both_builds_through_long_measurement(self):
        event = self.matrix_metadata('inbound-idle')
        selected = self.matrix_metadata('ordered-idle')
        self.assertEqual(event['hashes']['A'], selected['hashes']['A'])
        self.assertNotEqual(event['hashes']['B'][trial.SERVER], selected['hashes']['B'][trial.SERVER])
        for label, data in [('inbound-idle', event), ('ordered-idle', selected)]:
            with self.subTest(label=label):
                extended = self.matrix_metadata(label + '-tail', 'idle-tail')
                self.assertEqual(data['host'], extended['host'])
                self.assertEqual(data['javaArgs'], extended['javaArgs'])
                for side in 'AB':
                    self.assertEqual(data['hashes'][side], extended['hashes'][side])
                a, b = (data['hashes'][side] for side in 'AB')
                self.assertEqual({trial.SERVER, trial.TRANSPORT + 'OminiCatServer.java'},
                                 {name for name in a if a[name] != b[name]})
                if label == 'ordered-idle':
                    self.assertEqual(data['hashes']['fixture'], extended['hashes']['fixture'])
                    self.assertEqual(data['compiled'], extended['compiled'])

    def test_synthesis_requires_the_measured_frame_count_and_pacing_profile(self):
        path = trial.ROOT / 'reports/performance-audit/synthesis-frames-2027-01-01/paired.json'
        data = trial.parse_json(path.name, trial.privacy_check(path.name, path.read_bytes()))
        for field, value in (('responses', 3), ('warmup', 64), ('samples', 128)):
            variant = copy.deepcopy(data)
            row = next(r for r in variant['rows'] if r['scenario'] == 'paced-3s' and r['side'] == 'B')
            self.assertNotEqual(value, row[field])
            row[field] = value
            with self.assertRaises(ValueError):
                trial.summarize(variant)

    def test_runtime_view_checks_different_render_and_http_sample_counts(self):
        path = trial.ROOT / 'reports/performance-audit/runtime-snapshot-2027-01-01/paired.json'
        data = trial.parse_json(path.name, trial.privacy_check(path.name, path.read_bytes()))
        for case, count in [('render-1', 512), ('http-64', 8192)]:
            variant = copy.deepcopy(data)
            row = next(r for r in variant['rows'] if r['scenario'] == case)
            self.assertNotEqual(count, row['samples'])
            row['samples'] = count
            with self.assertRaises(ValueError):
                trial.summarize(variant)
