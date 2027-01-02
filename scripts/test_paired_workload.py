"""Completeness controls for deployed workload measurements."""
import ast
from contextlib import redirect_stdout
import copy
from io import StringIO
import unittest

import paired_workload as workload


class PairedWorkloadTest(unittest.TestCase):
    def test_workload_names_cannot_silently_replace_another_probe(self):
        # An imported dict has already discarded duplicate keys. Check declarations
        # including the derived workloads assigned after the main catalog.
        source = (workload.ROOT / 'scripts/paired_workload.py').read_text(encoding='utf-8')
        names = []
        for statement in ast.parse(source).body:
            if not isinstance(statement, ast.Assign):
                continue
            for target in statement.targets:
                if isinstance(target, ast.Name) and target.id == 'WORKLOADS':
                    names.extend(ast.literal_eval(key) for key in statement.value.keys)
                elif (isinstance(target, ast.Subscript) and isinstance(target.value, ast.Name)
                      and target.value.id == 'WORKLOADS'):
                    names.append(ast.literal_eval(target.slice))
        self.assertEqual(names, list(workload.WORKLOADS))

    @classmethod
    def setUpClass(cls):
        path = workload.ROOT / 'reports/performance-audit/body-read-2026-12-29/paired.json'
        cls.body = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))

    def test_complete_three_way_crossover(self):
        rows = self.body['rows']
        self.assertEqual('ABCCBABCAACBCABBAC', ''.join(row['variant'] for row in rows))
        output = StringIO()
        with redirect_stdout(output):
            workload.summarize(self.body)
        self.assertEqual(6, len(output.getvalue().splitlines()))

    def test_reset_includes_sparse_dense_overflow_and_commit_controls(self):
        path = workload.ROOT / 'reports/performance-audit/transcript-reset-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('reset', data['workload'])
        self.assertEqual('ABBABAABABBA', ''.join(row['variant'] for row in data['rows']))
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'256-0', '256-1', '10000-0', '10000-1', '10000-8', '10000-33',
                              '10000-100', '10000-101', '10000-2048', '256-256', 'commit'}, row['cases'].keys())

    def test_parallel_includes_zero_single_and_many_outputs(self):
        path = workload.ROOT / 'reports/performance-audit/parallel-recovery-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('parallel', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'1-0', '1-1', '4-1', '8-4', '4-256', '2-4096'}, row['cases'].keys())

    def test_worker_teardown_is_archived_separately_and_cannot_mask_missing_samples(self):
        spec = workload.WORKLOADS['parallel']
        rounds = [f'Iteration   {i}: 3 ns/op\n  gc.alloc.rate.norm: 4 B/op\n' for i in range(1, 7)]
        ns = [3] * 6
        allocated = [4] * 5
        full = workload.measurements(ns, allocated + [100], ''.join(rounds), spec)
        self.assertEqual({'ns': 3, 'bytes': 100}, full['teardown'])
        self.assertEqual(allocated, full['bytes'])
        missing = ''.join(rounds[:-1]) + 'Iteration   6: 3 ns/op\n  gc.count: 0\n'
        self.assertIsNone(workload.measurements(ns, allocated, missing, spec)['teardown']['bytes'])
        with self.assertRaises(ValueError):
            workload.measurements(ns, allocated, ''.join(rounds).replace('gc.alloc.rate.norm:', '', 1), spec)
        with self.assertRaises(ValueError):
            workload.measurements(ns, allocated, ''.join(rounds), spec)

    def test_evaluation_includes_direct_rules_and_actual_window_boundaries(self):
        path = workload.ROOT / 'reports/performance-audit/conversation-evaluation-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('evaluation', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'early', 'late', 'absent', 'missing', 'ratio', 'turn-256', 'turn-10000',
                              'dense-10000', 'repeat-10000'}, row['cases'].keys())
        data['hashes']['variants']['A']['sources'].pop(workload.CONVERSATION + 'ConversationMetrics.java')
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_rolling_boundaries_and_loopback_require_all_observations(self):
        import paired_turns
        folder = workload.ROOT / 'reports/performance-audit/rolling-evaluation-2026-12-29'

        def read(name):
            return workload.parse_json(name, workload.privacy_check(name, (folder / name).read_bytes()))

        jmh = read('paired.json')
        loopback = read('turns.json')
        self.assertEqual('rolling', jmh['workload'])
        self.assertEqual(jmh['hashes']['variants']['B']['jar'], loopback['hashes']['B'][workload.SERVER])
        baseline = workload.ROOT / 'reports/performance-audit/conversation-evaluation-2026-12-29/paired.json'
        previous = workload.parse_json('baseline', workload.privacy_check('baseline', baseline.read_bytes()))
        self.assertEqual(previous['hashes']['variants']['A']['jar'], loopback['hashes']['A'][workload.SERVER])
        self.assertEqual(previous['hashes']['variants']['B']['jar'], jmh['hashes']['variants']['A']['jar'])
        with redirect_stdout(StringIO()):
            workload.summarize(jmh)
            paired_turns.summarize(loopback)
        for mutate in [lambda d: d['rows'].pop(),
                       lambda d: d['rows'][0].update(side='B'),
                       lambda d: d['rows'][0]['latencyNs'].pop(),
                       lambda d: d['rows'][-1].update(firstNs=-1),
                       lambda d: d['rows'][7].update(secondNs=0),
                       lambda d: d['hashes']['B'].pop(paired_turns.EXTRA[0])]:
            with self.subTest(mutate=mutate):
                data = copy.deepcopy(loopback)
                mutate(data)
                with self.assertRaises(ValueError):
                    paired_turns.summarize(data)

    def test_cancelled_work_includes_normal_and_reverse_order_controls(self):
        path = workload.ROOT / 'reports/performance-audit/worker-cancellation-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('worker', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'single', 'batch-64', 'cancel-1', 'cancel-64', 'reverse-1024'}, row['cases'].keys())

    def test_executor_pressure_controls_use_the_same_server_artifacts(self):
        base = workload.ROOT / 'reports/performance-audit'
        full = base / 'worker-pressure-2026-12-29/paired.json'
        cancel = base / 'worker-cancellation-2026-12-29/paired.json'
        data = workload.parse_json(full.name, workload.privacy_check(full.name, full.read_bytes()))
        main = workload.parse_json(cancel.name, workload.privacy_check(cancel.name, cancel.read_bytes()))
        self.assertEqual('pressure', data['workload'])
        self.assertEqual(main['hashes']['variants'], data['hashes']['variants'])
        for path, current in [(full, data), (cancel, main)]:
            pilot = path.with_name('all-flag.json')
            initial = workload.parse_json(pilot.name, workload.privacy_check(pilot.name, pilot.read_bytes()))
            self.assertEqual(current['workload'], initial['workload'])
            self.assertEqual(current['hashes']['variants']['A'], initial['hashes']['variants']['A'])
            self.assertNotEqual(current['hashes']['variants']['B']['jar'], initial['hashes']['variants']['B']['jar'])
            with redirect_stdout(StringIO()):
                workload.summarize(initial)
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'1', '64', '65536'}, row['cases'].keys())

    def test_turn_collector_receives_the_selected_source_set(self):
        import paired_turns
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from unittest.mock import patch

        with TemporaryDirectory() as temp:
            base = Path(temp).resolve()
            for args, expected in [([], 'rolling'), (['--profile', 'literal'], 'literal')]:
                with patch.object(paired_turns, 'collect', side_effect=RuntimeError('before launch')) as collect:
                    with self.assertRaisesRegex(RuntimeError, 'before launch'):
                        paired_turns.main([str(base / 'data.json'), '--base', temp, *args])
                    collect.assert_called_once_with(base, expected)

    def test_literal_search_profile_binds_all_cases_to_the_same_two_server_jars(self):
        import paired_turns
        folder = workload.ROOT / 'reports/performance-audit/literal-search-2026-12-29'

        def checked(name):
            return workload.parse_json(name, workload.privacy_check(name, (folder / name).read_bytes()))

        jmh = checked('paired.json')
        socket = checked('turns.json')
        self.assertEqual('literal', jmh['workload'])
        self.assertEqual('literal', socket['profile'])
        for side in 'AB':
            self.assertEqual(jmh['hashes']['variants'][side]['jar'], socket['hashes'][side][workload.SERVER])
            for name, digest in jmh['hashes']['variants'][side]['sources'].items():
                self.assertEqual(digest, socket['hashes'][side][name])
        with redirect_stdout(StringIO()):
            workload.summarize(jmh)
            paired_turns.summarize(socket)
        for profile in ['rolling', 'invalid']:
            with self.assertRaises(ValueError):
                paired_turns.summarize(dict(socket, profile=profile))

    def test_prompt_includes_all_historical_controls_and_both_probe_hashes(self):
        path = workload.ROOT / 'reports/performance-audit/prompt-template-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('prompt', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual(9, len(row['cases']))
        data['hashes']['fixture'].pop('PromptCostProbe.java')
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_journal_includes_stable_rolling_and_contended_controls(self):
        path = workload.ROOT / 'reports/performance-audit/activity-journal-2026-12-29/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        self.assertEqual('journal', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        for row in data['rows']:
            self.assertEqual({'append', 'idle', 'repeat', 'alternating', 'rolling', 'concurrent'}, row['cases'].keys())

        pilot = path.with_name('flat.json')
        earlier = workload.parse_json(pilot.name, workload.privacy_check(pilot.name, pilot.read_bytes()))
        with redirect_stdout(StringIO()):
            workload.summarize(earlier)
        self.assertEqual(earlier['hashes']['variants']['A'], data['hashes']['variants']['A'])
        self.assertEqual(earlier['hashes']['fixture'], data['hashes']['fixture'])
        self.assertNotEqual(earlier['hashes']['variants']['B'], data['hashes']['variants']['B'])

        for name in ('invalidate', 'description'):
            extra = path.with_name(name + '.json')
            probe = workload.parse_json(name, workload.privacy_check(name, extra.read_bytes()))
            self.assertEqual('journal-write', probe['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(probe)
            self.assertEqual(earlier['hashes']['variants']['B'], probe['hashes']['variants']['A'])
            self.assertEqual(earlier['hashes']['probe'], probe['hashes']['probe'])
            if name == 'description':
                self.assertEqual(data['hashes']['variants']['B']['sources'],
                                 probe['hashes']['variants']['B']['sources'])

    def test_revisions_share_one_baseline_and_one_fixture(self):
        for key, label in [('sse', 'sse-stream'), ('vad', 'pcm-energy')]:
            with self.subTest(workload=key):
                root = workload.ROOT / f'reports/performance-audit/{label}-2026-12-29'
                initial, revised = [workload.parse_json(p.name, workload.privacy_check(p.name, p.read_bytes()))
                                    for p in [root / 'initial.json', root / 'paired.json']]
                for sample in [initial, revised]:
                    self.assertEqual(key, sample['workload'])
                    with redirect_stdout(StringIO()):
                        workload.summarize(sample)
                self.assertEqual(initial['hashes']['variants']['A'], revised['hashes']['variants']['A'])
                self.assertEqual(initial['hashes']['fixture'], revised['hashes']['fixture'])
                self.assertNotEqual(initial['hashes']['variants']['B'], revised['hashes']['variants']['B'])

    def test_registry_trials_use_one_baseline_and_one_fixture(self):
        folder = workload.ROOT / 'reports/performance-audit/plugin-creation-2026-12-30'
        def read(file):
            data = workload.parse_json(file, workload.privacy_check(file, (folder / file).read_bytes()))
            self.assertEqual('registry', data['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            return data['hashes']

        first = read('monitor.json')
        second = read('paired.json')
        self.assertEqual(first['variants']['A'], second['variants']['A'])
        self.assertEqual(first['fixture'], second['fixture'])
        self.assertNotEqual(first['variants']['B'], second['variants']['B'])

    def test_completing_and_cancelling_live_handles_use_the_same_two_artifacts(self):
        def read(label):
            path = workload.ROOT / f'reports/performance-audit/{label}-2026-12-30/paired.json'
            return workload.parse_json(label, workload.privacy_check(label, path.read_bytes()))

        finished = read('async-retirement')
        cancelled = read('async-releases')
        self.assertEqual('cancel-cycle', cancelled['workload'])
        self.assertEqual(read('cancellation-reset')['hashes']['fixture'], cancelled['hashes']['fixture'])
        for key in ('probe', 'variants'):
            self.assertEqual(finished['hashes'][key], cancelled['hashes'][key])
        with redirect_stdout(StringIO()):
            workload.summarize(cancelled)
        self.assertEqual({'0', '1', '4', '64'}, cancelled['rows'][0]['cases'].keys())

    def test_chat_events_recheck_the_original_http_baseline(self):
        def read(label):
            path = workload.ROOT / f'reports/performance-audit/{label}/paired.json'
            return workload.parse_json(label, workload.privacy_check(label, path.read_bytes()))['hashes']

        direct = read('chat-events-2026-12-30')
        loopback = read('chat-loopback-2026-12-30')
        self.assertEqual(read('speech-control-2026-12-30'), loopback)
        previous = read('body-deadline-2026-12-30')
        self.assertEqual(previous['fixture'], loopback['fixture'])
        self.assertEqual(previous['variants']['A'], loopback['variants']['A'])
        self.assertEqual(read('sse-stream-2026-12-29')['fixture'], direct['fixture'])
        self.assertEqual(direct['probe'], loopback['probe'])
        self.assertEqual(direct['variants']['B']['jar'], loopback['variants']['B']['jar'])
        for file, digest in direct['variants']['B']['sources'].items():
            self.assertEqual(loopback['variants']['B']['sources'][file], digest)

    def test_upload_recheck_uses_the_same_original_build_and_adds_ten_millisecond_audio(self):
        audit = workload.ROOT / 'reports/performance-audit'
        def read(label):
            p = audit / f'transcription-{label}-2026-12-30/paired.json'
            return workload.parse_json(label, workload.privacy_check(label, p.read_bytes()))
        previous, updated = read('trial'), read('upload')
        before, after = [data['hashes']['variants'] for data in (previous, updated)]
        self.assertEqual(before['A'], after['A'])
        self.assertNotEqual(before['B']['jar'], after['B']['jar'])
        self.assertEqual(set(previous['rows'][0]['cases']) | {'append-320', 'append-mixed'}, set(updated['rows'][0]['cases']))

    def test_long_warmup_keeps_the_same_parallel_artifacts(self):
        def read(label):
            path = workload.ROOT / f'reports/performance-audit/parallel-{label}-2026-12-30/paired.json'
            return workload.parse_json(label, workload.privacy_check(label, path.read_bytes()))

        short, long = read('deadline'), read('steady')
        self.assertEqual(short['hashes'], long['hashes'])
        self.assertEqual(short['host'], long['host'])
        self.assertEqual('16', long['args'][long['args'].index('-wi') + 1])
        long['args'] = short['args']
        with self.assertRaises(ValueError):
            workload.summarize(long)

    def test_phrase_creation_and_matching_share_builds(self):
        folder = workload.ROOT / 'reports/performance-audit'
        def read(profile):
            path = folder / f'{profile}-2027-01-01/paired.json'
            data = workload.parse_json(profile, workload.privacy_check(profile, path.read_bytes()))
            self.assertEqual(profile, data['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            return data['hashes']

        creation = read('phrase-setup')
        evaluation = read('mixed-search')
        self.assertEqual(creation['probe'], evaluation['probe'])
        for side in 'AB':
            self.assertEqual(creation['variants'][side]['jar'], evaluation['variants'][side]['jar'])
            key = workload.CONVERSATION + 'LiteralSearch.java'
            self.assertEqual(creation['variants'][side]['sources'][key], evaluation['variants'][side]['sources'][key])

    def test_window_matrices_compare_the_same_two_server_builds(self):
        audit = workload.ROOT / 'reports/performance-audit'
        jars = []
        for case in ['window-prompt', 'window-eval', 'window-restore']:
            p = audit / f'{case}-2027-01-01/paired.json'
            data = workload.parse_json(case, workload.privacy_check(case, p.read_bytes()))
            self.assertEqual(case, data['workload'])
            sides = data['hashes']['variants']
            jars.append((sides['A']['jar'], sides['B']['jar'], data['hashes']['probe']))
        self.assertEqual(1, len(set(jars)))

    def test_current_and_historical_evaluators_need_one_interval_implementation(self):
        import paired_turns as turns
        folder = workload.ROOT / 'reports/performance-audit'
        old = workload.CONVERSATION + 'DisjointIntervals.java'
        new = workload.CONVERSATION + 'OrderedIntervals.java'
        self.assertTrue((workload.ROOT / new).is_file())
        for name, key, check in [('window-eval-2027-01-01/paired.json', 'paired', workload.summarize),
                                 ('rolling-evaluation-2026-12-29/turns.json', 'turns', turns.summarize)]:
            raw = (folder / name).read_bytes()
            data = workload.parse_json(key, workload.privacy_check(key, raw))
            hashes = data['hashes']
            actual = hashes['variants']['B']['sources'] if key == 'paired' else hashes['B']
            digest = actual.pop(old)
            with self.assertRaises(ValueError):
                check(data)
            actual[new] = workload.sha(workload.ROOT / new)
            with redirect_stdout(StringIO()):
                check(data)
            actual[old] = digest
            with self.assertRaises(ValueError):
                check(data)

    def test_combined_interval_comparison_keeps_the_disjoint_baseline(self):
        folder = workload.ROOT / 'reports/performance-audit'
        original, current, totals = [workload.parse_json(key, workload.privacy_check(key, (
            folder / (key + '-2027-01-01') / 'paired.json').read_bytes()))
            for key in ('ordered-intervals', 'combined-intervals', 'speaker-totals')]
        with redirect_stdout(StringIO()):
            workload.summarize(current)
        self.assertEqual('intervals', current['workload'])
        self.assertEqual(original['hashes']['fixture'], current['hashes']['fixture'])
        self.assertEqual(original['hashes']['variants']['A'], current['hashes']['variants']['A'])
        self.assertEqual(totals['hashes']['probe'], current['hashes']['probe'])
        for report, side in ((original, 'A'), (current, 'B')):
            self.assertEqual(report['hashes']['variants']['B']['jar'], totals['hashes']['variants'][side]['jar'])

    def test_short_and_long_prompt_comparisons_share_the_same_artifacts(self):
        folder = workload.ROOT / 'reports/performance-audit'
        short, long = [workload.parse_json(key, workload.privacy_check(key, (
            folder / (key + '-2027-01-01') / 'paired.json').read_bytes()))
            for key in ('short-templates', 'template-history')]
        with redirect_stdout(StringIO()):
            workload.summarize(short)
            workload.summarize(long)
        self.assertEqual('window-prompt', long['workload'])
        for key in ('probe', 'variants'):
            self.assertEqual(short['hashes'][key], long['hashes'][key])

    def test_interval_comparison_binds_both_sides_to_their_own_sources(self):
        path = workload.ROOT / 'reports/performance-audit/ordered-intervals-2027-01-01/paired.json'
        data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
        baseline = data['hashes']['variants']['A']['sources']
        old = workload.CONVERSATION + 'DisjointIntervals.java'
        new = workload.CONVERSATION + 'OrderedIntervals.java'
        baseline[new] = baseline.pop(old)
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_overlap_repeat_uses_the_same_artifacts(self):
        observations = []
        for name in ('adjacent', 'adjacent-repeat'):
            path = workload.ROOT / f'reports/performance-audit/{name}-2027-01-01/paired.json'
            data = workload.parse_json(name, workload.privacy_check(name, path.read_bytes()))
            self.assertEqual('adjacent', data['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            observations.append(data)
        first, second = observations
        self.assertEqual(first['hashes'], second['hashes'])
        self.assertNotEqual(first['rows'], second['rows'])

    def test_follow_up_workloads_require_every_case_and_both_artifacts(self):
        matrix = {
            'media-scan': ('media-scan-2027-01-02', 17),
            'sse': ('sse-stream-2026-12-29', 7),
            'release-batch': ('release-batch-2027-01-02', 6),
            'mic-ingress': ('mic-ingress-2027-01-02', 7),
            'queue-alarms': ('queue-alarms-2027-01-02', 9),
            'timeout-phases': ('timeout-phases-2027-01-02', 8),
            'live-rules': ('live-rules-2027-01-01', 16),
            'time-order': ('time-order-2027-01-01', 8),
            'first-duration': ('first-duration-2027-01-01', 13),
            'adjacent': ('adjacent-2027-01-01', 12),
            'coverage-size': ('coverage-size-2027-01-01', 15),
            'speaker-lookup': ('speaker-lookup-2027-01-01', 8),
            'speaker-union': ('speaker-union-2027-01-01', 11),
            'time-series': ('time-series-2027-01-01', 29),
            'numbered-phrases': ('numbered-phrases-2027-01-01', 14),
            'numbered-reports': ('numbered-reports-2027-01-01', 11),
            'turn-commit': ('turn-commit-2027-01-01', 17),
            'turn-preload': ('turn-preload-2027-01-01', 6),
            'turn-shapes': ('turn-shapes-2027-01-01', 4),
            'first-hits': ('first-hits-2027-01-01', 21),
            'dense-combined': ('dense-combined-2027-01-01', 9),
            'preload-total': ('preload-total-2027-01-01', 6),
            'timer-close': ('timer-close-2027-01-01', 6),
            'wide-start': ('wide-policy-start-2027-01-01', 16),
            'wide-next': ('wide-policy-next-2027-01-01', 6),
            'policy-start': ('first-boundaries-2027-01-01', 12),
            'policy-next': ('later-boundaries-2027-01-01', 9),
            'excerpts': ('moving-excerpts-2027-01-01', 9),
            'reports': ('evaluation-reports-2027-01-01', 8),
            'speaker-totals': ('speaker-totals-2027-01-01', 7),
            'intervals': ('ordered-intervals-2027-01-01', 10),
            'short-templates': ('short-templates-2027-01-01', 8),
            'window-prompt': ('window-prompt-2027-01-01', 9),
            'window-eval': ('window-eval-2027-01-01', 4),
            'window-restore': ('window-restore-2027-01-01', 4),
            'checkpoints': ('step-checkpoints-2027-01-01', 12),
            'plugin-types': ('plugin-types-2027-01-01', 6),
            'speech-default': ('synthesis-default-2027-01-01', 3),
            'split': ('channel-split-2026-12-30', 8),
            'media-write': ('media-write-2027-01-01', 22),
            'result-wire': ('result-wire-2027-01-01', 16),
            'evidence-wire': ('evidence-wire-2027-01-02', 21),
            'transcript-write': ('transcript-write-2027-01-01', 19),
            'transcript-read': ('transcript-read-2027-01-02', 12),
            'audio-fields': ('audio-fields-2027-01-02', 13),
            'control-read': ('control-read-2027-01-01', 8),
            'control-write': ('control-write-2027-01-01', 8),
            'text-count': ('text-count-2026-12-30', 15),
            'delivery': ('body-delivery-2026-12-30', 4),
            'delivery-asr': ('transcript-delivery-2026-12-30', 2),
            'inline-media': ('inline-media-2026-12-30', 12),
            'text-read': ('plain-text-read-2026-12-30', 9),
            'text-write': ('plain-text-write-2026-12-30', 9),
            'plain-strings': ('plain-strings-2026-12-30', 9),
            'inbound': ('inbound-frames-2026-12-30', 9),
            'media': ('media-snapshots-2026-12-30', 9),
            'chat-upload': ('chat-upload-2026-12-30', 7),
            'composite': ('composite-calls-2026-12-30', 8),
            'branch-call': ('branch-calls-2026-12-30', 3),
            'unicode-wire': ('unicode-wire-2026-12-30', 8),
            'fork-failure': ('failed-join-2026-12-30', 5),
            'inbox': ('session-input-2026-12-30', 7),
            'routing': ('session-routing-2026-12-30', 9),
            'routing-steady': ('session-warmup-2026-12-30', 3),
            'result-codec': ('result-encoding-2026-12-30', 6),
            'wire-text': ('text-buffer-2026-12-30', 8),
            'parallel': ('parallel-deadline-trial-2026-12-30', 6),
            'fork-reset': ('parallel-deadline-2026-12-30', 9),
            'fork-steady': ('parallel-steady-2026-12-30', 3),
            'wire': ('outbound-frames-2026-12-30', 9),
            'upload': ('transcription-trial-2026-12-30', 6),
            'utterance': ('transcription-upload-2026-12-30', 8),
            'events': ('chat-events-2026-12-30', 7),
            'events-http': ('chat-loopback-2026-12-30', 6),
            'event-window': ('event-window-2027-01-02', 10),
            'event-window-http': ('event-window-http-2027-01-02', 5),
            'speech-control': ('speech-control-2026-12-30', 1),
            'action-slots': ('action-slots-2027-01-02', 11),
            'action-retire': ('action-retire-2027-01-02', 11),
            'retirement': ('async-retirement-2026-12-30', 4),
            'deadline': ('body-deadline-2026-12-30', 6),
            'cancel-cycle': ('cancellation-reset-2026-12-30', 4),
            'echo-identity': ('echo-identity-2027-01-01', 2),
            'registry': ('plugin-creation-2026-12-30', 6),
            'response': ('buffered-response-2026-12-29', 8),
            'vad': ('pcm-energy-2026-12-29', 10),
        }
        for key, (label, count) in matrix.items():
            with self.subTest(workload=key):
                path = workload.ROOT / f'reports/performance-audit/{label}/paired.json'
                data = workload.parse_json(path.name, workload.privacy_check(path.name, path.read_bytes()))
                self.assertEqual(key, data['workload'])
                with redirect_stdout(StringIO()):
                    workload.summarize(data)
                self.assertEqual(12, len(data['rows']))
                for row in data['rows']:
                    self.assertEqual(count, len(row['cases']))
                for side in 'AB':
                    altered = copy.deepcopy(data)
                    altered['hashes']['variants'][side]['sources'].popitem()
                    with self.assertRaises(ValueError):
                        workload.summarize(altered)
                data['rows'][-1]['cases'].popitem()
                with self.assertRaises(ValueError):
                    workload.summarize(data)

    def test_packet_wait_covers_short_audio_full_packets_and_whole_response(self):
        key = 'pcm-progress'
        path = workload.ROOT / 'reports/performance-audit/pcm-progress-2027-01-02/paired.json'
        data = workload.parse_json(key, workload.privacy_check(key, path.read_bytes()))
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        self.assertEqual(key, data['workload'])
        self.assertEqual({'A': 'disabled', 'B': 'disabled', 'C': 'content'}, workload.WORKLOADS[key]['variants'])
        self.assertEqual(18, len(data['rows']))
        self.assertTrue(all(len(row['cases']) == 6 for row in data['rows']))
        a, b = [data['hashes']['variants'][k]['sources'] for k in 'AB']
        self.assertEqual(set(a), set(b))
        self.assertEqual({workload.BODY + name + '.java' for name in
                          ('SpeechFactory', 'SpeechPcm', 'CompatibleClient')},
                         {k for k in a if a[k] != b[k]})
        other = workload.ROOT / 'reports/performance-audit/pcm-progress-repeat-2027-01-02/paired.json'
        repeat = workload.parse_json(key, workload.privacy_check(key, other.read_bytes()))
        with redirect_stdout(StringIO()):
            workload.summarize(repeat)
        for name in ('workload', 'hashes', 'host', 'heap', 'args'):
            self.assertEqual(data[name], repeat[name])
        self.assertNotEqual(data['rows'], repeat['rows'])
        del data['rows'][0]['cases']['pcm-240002-idle']
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_stream_and_local_http_compare_the_same_event_parser_revisions(self):
        def variants(name):
            path = workload.ROOT / f'reports/performance-audit/{name}-2027-01-02/paired.json'
            return workload.parse_json(name, workload.privacy_check(name, path.read_bytes()))['hashes']['variants']

        direct = variants('event-window')
        http = variants('event-window-http')
        for side in 'AB':
            self.assertEqual(direct[side]['jar'], http[side]['jar'])
            for key, digest in direct[side]['sources'].items():
                self.assertEqual(digest, http[side]['sources'][key])
        sources = [http[side]['sources'] for side in 'AB']
        self.assertEqual({workload.BODY + 'ChatFactory.java', workload.BODY + 'ChatDelta.java'},
                         {key for key in sources[0] if sources[0][key] != sources[1][key]})

    def test_active_owner_retirement_and_emission_use_the_same_runtime(self):
        def load(label):
            path = workload.ROOT / 'reports/performance-audit' / (label + '-2027-01-02') / 'paired.json'
            data = workload.parse_json(label, workload.privacy_check(label, path.read_bytes()))
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            return data

        retirement, stream = load('active-owner'), load('owner-stream')
        self.assertEqual('active-owner', retirement['workload'])
        self.assertEqual('live-cancellation', stream['workload'])
        self.assertEqual(retirement['hashes']['probe'], stream['hashes']['probe'])
        self.assertEqual(retirement['host'], stream['host'])
        a, b = [retirement['hashes']['variants'][s] for s in 'AB']
        self.assertEqual({workload.CORE + 'PipelineSession.java'},
                         {path for path in a['sources'] if a['sources'][path] != b['sources'][path]})
        for side, current in zip('AB', (a, b)):
            other = stream['hashes']['variants'][side]
            self.assertEqual(current['jar'], other['jar'])
            self.assertTrue(other['sources'].items() <= current['sources'].items())

    def test_active_cancellation_checks_include_controls(self):
        path = workload.ROOT / 'reports/performance-audit/live-cancellation-2027-01-02/paired.json'
        data = workload.parse_json('poll', workload.privacy_check('poll', path.read_bytes()))
        self.assertEqual('live-cancellation', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        cases = data['rows'][0]['cases']
        for source in ('worker', 'callback'):
            self.assertIn('checked-' + source + '-512', cases)
            self.assertIn(source + '-512', cases)
        del cases['callback-512']
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_mixed_queue_repeat_preserves_the_steady_state_inputs_and_builds(self):
        def trial(key):
            path = workload.ROOT / f'reports/performance-audit/{key}-2027-01-02/paired.json'
            data = workload.parse_json(key, workload.privacy_check(key, path.read_bytes()))
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            self.assertEqual(key, data['workload'])
            return data

        first = trial('session-reset')
        repeat = trial('session-reset-mixed')
        for key in ('hashes', 'host', 'args', 'heap'):
            self.assertEqual(first[key], repeat[key])
        self.assertEqual(['mixed-512', 'mixed-65536'], workload.WORKLOADS['session-reset-mixed']['scenarios'])

    def test_session_fifo_bursts_and_admission_use_the_same_revisions(self):
        import session_admission as admission
        folder = workload.ROOT / 'reports/performance-audit/queue-cursor-2027-01-02'

        def read(name):
            return workload.parse_json(name, workload.privacy_check(name, (folder / name).read_bytes()))

        data = read('paired.json')
        initial = read('initial-paired.json')
        self.assertEqual('queue-cursor', initial['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(initial)
        self.assertEqual(initial['hashes']['variants']['A'], data['hashes']['variants']['A'])
        self.assertEqual(initial['hashes']['fixture'], data['hashes']['fixture'])
        queue = workload.CORE + 'SessionQueue.java'
        self.assertNotEqual(initial['hashes']['variants']['B']['sources'][queue],
                            data['hashes']['variants']['B']['sources'][queue])
        self.assertEqual('queue-cursor', data['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        self.assertEqual(12, len(data['rows']))
        self.assertTrue(all(len(row['cases']) == 9 for row in data['rows']))
        sources = [data['hashes']['variants'][k]['sources'] for k in 'AB']
        self.assertEqual({admission.SESSION, workload.CORE + 'SessionQueue.java'},
                         {name for name in sources[0] if sources[0][name] != sources[1][name]})
        first = None
        for feature in (17, 21, 25):
            timed = read(f'java{feature}.json')
            with redirect_stdout(StringIO()):
                admission.summarize(timed, feature)
            earlier = read(f'initial-java{feature}.json')
            with redirect_stdout(StringIO()):
                admission.summarize(earlier, feature)
            self.assertEqual(earlier['baseCommit'], timed['baseCommit'])
            self.assertEqual(earlier['probeSha256'], initial['hashes']['probe'])
            self.assertEqual(earlier['variants']['A'], timed['variants']['A'])
            self.assertEqual(timed['probeSha256'], data['hashes']['probe'])
            for side, src in zip('AB', sources):
                self.assertEqual(src[admission.SESSION], timed['variants'][side]['PipelineSession.java'])
            if first is None:
                first = timed
            for name in ('variants', 'fixtureSourceSha256', 'probeSha256', 'baseCommit'):
                self.assertEqual(first[name], timed[name])
        del data['rows'][0]['cases']['callback-512']
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_content_clock_uses_the_same_candidate_with_and_without_renewal(self):
        key = 'content-timeout'
        path = workload.ROOT / 'reports/performance-audit/content-timeout-2027-01-01/paired.json'
        data = workload.parse_json(key, workload.privacy_check(key, path.read_bytes()))
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        self.assertEqual(key, data['workload'])
        self.assertEqual({'A': 'disabled', 'B': 'disabled', 'C': 'content'}, workload.WORKLOADS[key]['variants'])
        self.assertEqual(18, len(data['rows']))
        self.assertTrue(all(len(row['cases']) == 6 for row in data['rows']))
        a, b = [data['hashes']['variants'][k]['sources'] for k in 'AB']
        self.assertEqual({workload.BODY + 'ResponseBudget.java'}, set(b) - set(a))
        self.assertEqual({workload.BODY + name + '.java' for name in
                          ('ChatFactory', 'CompatibleClient', 'PublisherInputStream', 'BodyDeadline')},
                         {k for k in a if a[k] != b[k]})
        data['rows'].pop()
        with self.assertRaises(ValueError):
            workload.summarize(data)

    def test_rejects_missing_cases_or_mixed_runs(self):
        for mutate in [lambda d: d['rows'].pop(),
                       lambda d: d['rows'][2].update(variant='B'),
                       lambda d: d['rows'][2]['cases'].pop('4096'),
                       lambda d: d['rows'][0]['cases']['64']['ns'].pop(),
                       lambda d: d['rows'][0]['cases']['64'].update(bytes=[-1] * 5),
                       lambda d: d['hashes']['variants']['B'].update(jar=d['hashes']['variants']['A']['jar']),
                       lambda d: d['hashes']['variants']['A'].update(sources={}),
                       lambda d: d.update(heap=['-Xms128m', '-Xmx128m'])]:
            with self.subTest(mutate=mutate):
                data = copy.deepcopy(self.body)
                mutate(data)
                with self.assertRaises(ValueError):
                    workload.summarize(data)
