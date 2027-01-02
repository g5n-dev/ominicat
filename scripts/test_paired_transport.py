import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_transport as trial


ARCHIVES = {
    'assembly': 'session-assembly-2026-12-29',
    'drain-late': 'drain-completion-2026-12-30',
    'reset-limit': 'reset-deadline-2026-12-30',
    'wildcard': 'wildcard-port-2026-12-30',
    'startup': 'session-initialization-2026-12-30',
    'assets': 'studio-assets-2026-12-30',
    'flush': 'transport-flush-2027-01-01',
    'speech-pcm': 'synthesis-frames-2027-01-01',
    'runtime-view': 'runtime-snapshot-2027-01-01',
    'turn-decoding': 'turn-decoding-2027-01-02',
    'turn-timing': 'turn-timing-2027-01-01',
    'configured-long': 'offline-long-2027-01-01',
    'configured': 'offline-configs-2027-01-01',
    'voice-base': 'voice-chain-2027-01-01',
    'voice-chunks': 'voice-chunks-2027-01-01',
    'speech-queue-off': 'speech-queue-off-2027-01-01',
    'speech-overlap': 'speech-overlap-2027-01-01',
    'upstream-off': 'upstream-off-2027-01-01',
    'upstream-wait': 'upstream-wait-2027-01-01',
    'queue-deadline-off': 'queue-deadline-off-2027-01-01',
    'queue-deadline': 'queue-deadline-2027-01-01',
    'first-speech-off': 'first-speech-off-2027-01-02',
    'first-speech': 'first-speech-2027-01-02',
    'streaming-example': 'streaming-example-2027-01-02',
    'callback-reset': 'callback-reset-2027-01-02',
    'action-recovery': 'action-recovery-2027-01-02',
    'evidence-reports': 'evidence-reports-2027-01-02',
    'callback-base': 'callback-base-2027-01-02',
    'audio-turns': 'audio-turns-2027-01-02',
    'extra-turns': 'extra-turns-2027-01-02',
    'combined-turns': 'combined-turns-2027-01-02',
    'audio-socket': 'audio-socket-2027-01-02',
    'audio-writes': 'audio-writes-2027-01-02',
    'mic-socket': 'mic-socket-2027-01-02',
    'mic-writes': 'mic-writes-2027-01-02',
    'timeout-counts': 'timeout-counts-2027-01-01',
    'capacity': 'capacity-2027-01-01',
    'yaml': 'yaml-settings-2027-01-01',
    'writes': 'write-deadline-2027-01-01',
    'endpoint': 'endpoint-2027-01-01',
    'worker-expiry': 'worker-expiry-2027-01-01',
    'assembly-drain': 'assembly-drain-2027-01-01',
    'reset-drain': 'reset-drain-2027-01-01',
    'burst-writes': 'burst-writes-2027-01-01',
    'burst-timed': 'burst-timed-2027-01-01',
    'burst-reset': 'burst-reset-2027-01-01',
    'reply-cost': 'reply-cost-2027-01-01',
    'reply-timed': 'reply-timed-2027-01-01',
    'reply-reset': 'reply-reset-2027-01-01',
    'pcm-replies': 'pcm-replies-2027-01-01',
    'pcm-replies-off': 'pcm-replies-off-2027-01-01',
    'long-replies': 'long-replies-2027-01-01',
    'group-text': 'group-text-2027-01-01',
    'group-pcm': 'group-pcm-2027-01-01',
    'group-reset': 'group-reset-2027-01-01',
    'shared-loop': 'shared-loop-2027-01-01',
    'rate-loop': 'rate-loop-2027-01-01',
    'free-loop': 'free-loop-2027-01-01',
    'fixed-loop': 'fixed-loop-2027-01-01',
    'entry-assembly': 'entry-assembly-2027-01-01',
    'entry-reset': 'entry-reset-2027-01-01',
    'entry-plain': 'entry-plain-2027-01-01',
    'write-clock': 'write-clock-2027-01-01',
    'clock-burst': 'clock-burst-2027-01-01',
    'clock-socket': 'clock-socket-2027-01-01',
    'echo-preflight': 'echo-preflight-2027-01-01',
    'owned-tail': 'owned-tail-2027-01-01',
    'owned-stages': 'owned-stages-2027-01-01',
    'control-reset': 'control-reset-2027-01-01',
}


class TransportEvidenceTest(unittest.TestCase):
    def saved(self, workload, archive=None):
        label = archive or ARCHIVES[workload]
        path = trial.ROOT / 'reports/performance-audit' / label / 'paired.json'
        data = trial.parse_json(label, trial.privacy_check(label, path.read_bytes()))
        self.assertEqual(workload, data['workload'])
        with redirect_stdout(StringIO()):
            trial.summarize(data)
        return data

    def test_saved_exchanges_require_all_samples_and_both_sources(self):
        for workload in ARCHIVES:
            data = self.saved(workload)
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

    def matrix_metadata(self, workload, archive=None):
        data = self.saved(workload, archive)
        data.pop('rows')
        return data

    def test_overdue_worker_comparison_keeps_the_same_reset_policy(self):
        data = self.matrix_metadata('worker-expiry')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual(set(a), set(b))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'SessionDeadline.java',
                          trial.TRANSPORT + 'WebSocketEndpoint.java'}, {key for key in a if a[key] != b[key]})
        spec = trial.WORKLOADS['worker-expiry']
        self.assertEqual(['deadline'], spec['flags'])
        self.assertFalse(spec['candidate_args'])
        self.assertEqual(trial.WORKLOADS['reset-limit']['cases'], spec['cases'])

    def test_overlapping_deadlines_use_the_same_runtime_for_setup_and_reset(self):
        setup = self.matrix_metadata('assembly-drain')
        resets = self.matrix_metadata('reset-drain')
        for side in 'AB':
            self.assertEqual(setup['hashes'][side], resets['hashes'][side])
        a, b = (setup['hashes'][side] for side in 'AB')
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WebSocketEndpoint.java',
                          trial.TRANSPORT + 'PipelineAssembly.java'}, {key for key in a if a[key] != b[key]})
        for key, original in [('assembly-drain', setup), ('reset-drain', resets)]:
            self.assertEqual(original, self.matrix_metadata(key, key + '-repeat-2027-01-01'))
            self.assertEqual(['overlap'], trial.WORKLOADS[key]['flags'])
            self.assertFalse(trial.WORKLOADS[key].get('candidate_args'))

    def test_queued_write_comparisons_use_the_same_artifacts_and_fixtures(self):
        baseline = self.matrix_metadata('burst-writes')
        a, b = (baseline['hashes'][side] for side in 'AB')
        self.assertEqual({trial.TRANSPORT + 'WebSocketWrites.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WebSocketEndpoint.java',
                          trial.TRANSPORT + 'WriteDeadline.java'}, {key for key in a if a[key] != b[key]})
        for name, flags in [('burst-writes', ['writes', 'A']), ('burst-timed', ['writes', 'C']),
                            ('burst-reset', ['deadline'])]:
            data = self.matrix_metadata(name)
            for side in 'AB':
                self.assertEqual(baseline['hashes'][side], data['hashes'][side])
            spec = trial.WORKLOADS[name]
            self.assertEqual(flags, spec['flags'])
            self.assertFalse(spec.get('candidate_args'))
            if name != 'burst-reset':
                self.assertEqual(baseline['compiled'], data['compiled'])
                self.assertEqual(trial.WORKLOADS['flush']['cases'], spec['cases'])
            else:
                self.assertEqual(trial.WORKLOADS['control-reset']['cases'], spec['cases'])

    def test_write_completion_keeps_grouping_and_direct_controls_comparable(self):
        for old, new, combined in [('burst-writes', 'reply-cost', 'reply-combined-2027-01-01'),
                                   ('burst-timed', 'reply-timed', 'reply-both-2027-01-01'),
                                   ('burst-reset', 'reply-reset', None)]:
            previous = self.matrix_metadata(old)
            latest = self.matrix_metadata(new)
            a, b = (latest['hashes'][side] for side in 'AB')
            self.assertEqual(previous['hashes']['B'], a)
            self.assertEqual(set(a), set(b))
            self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WebSocketWrites.java'},
                             {k for k in a if a[k] != b[k]})
            self.assertEqual(previous['compiled'], latest['compiled'])
            for key in ('cases', 'flags', 'warmup', 'samples'):
                self.assertEqual(trial.WORKLOADS[old][key], trial.WORKLOADS[new][key])
            if combined:
                direct = self.matrix_metadata(old, combined)
                self.assertEqual(previous['hashes']['A'], direct['hashes']['A'])
                self.assertEqual(b, direct['hashes']['B'])
                self.assertEqual(latest['compiled'], direct['compiled'])
                self.assertEqual(latest['hashes']['fixture'], direct['hashes']['fixture'])

    def test_first_pcm_series_include_the_echo_and_share_the_burst_artifacts(self):
        data = self.matrix_metadata('pcm-replies')
        self.assertEqual(self.matrix_metadata('burst-writes')['hashes']['A'], data['hashes']['A'])
        self.assertEqual({'pcm-16k': 17, 'pcm-1': 2, 'pcm-4': 5, 'pcm-16': 17, 'pcm-32': 33},
                         trial.WORKLOADS['pcm-replies']['cases'])
        for name, mode in [('pcm-replies', 'C'), ('pcm-replies-off', 'A'), ('long-replies', 'C')]:
            self.assertEqual(trial.WORKLOADS[name]['flags'], ['writes', mode])
            control = self.matrix_metadata(name)
            self.assertEqual(control['compiled'], data['compiled'])
            self.assertEqual(control['hashes'], data['hashes'])
        self.assertEqual(trial.WORKLOADS['pcm-replies']['cases'], trial.WORKLOADS['pcm-replies-off']['cases'])

    def test_cross_connection_pressure_uses_the_same_servers_as_text_audio_and_reset(self):
        for key in ('shared-loop', 'group-text'):
            self.assertEqual(self.matrix_metadata(key), self.matrix_metadata(key, key + '-repeat-2027-01-01'))
        shared = self.matrix_metadata('shared-loop')
        a, b = (shared['hashes'][side] for side in 'AB')
        self.assertEqual(a, self.matrix_metadata('pcm-replies')['hashes']['B'])
        self.assertEqual(set(a), set(b))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WebSocketWrites.java'},
                         {k for k in a if a[k] != b[k]})
        for name in ('group-text', 'group-pcm', 'group-reset'):
            control = self.matrix_metadata(name)
            for side in 'AB':
                self.assertEqual(control['hashes'][side], shared['hashes'][side])
            self.assertEqual(control['compiled']['TransportTrial.class'], shared['compiled']['TransportTrial.class'])
        cases = trial.WORKLOADS['shared-loop']['cases']
        for placement in ('same', 'other'):
            self.assertEqual(1, cases[placement + '-stalled'])
            for length in (64, 128, 256):
                self.assertEqual(length + 1, cases[f'{placement}-{length}'])

    def test_shared_loop_rate_includes_every_interval_and_reuses_the_same_artifacts(self):
        source = self.matrix_metadata('shared-loop')
        free = self.matrix_metadata('free-loop')
        paced = self.matrix_metadata('rate-loop')
        self.assertEqual(free['hashes'], paced['hashes'])
        self.assertEqual(free['compiled'], paced['compiled'])
        for side in 'AB':
            self.assertEqual(source['hashes'][side], paced['hashes'][side])
        self.assertEqual([], trial.WORKLOADS['free-loop']['flags'])
        self.assertEqual(['spaced'], trial.WORKLOADS['rate-loop']['flags'])
        self.assertEqual(1_500_000, trial.WORKLOADS['rate-loop']['spacing_ns'])
        for name in ('free-loop', 'rate-loop'):
            data = self.saved(name)
            row = data['rows'][0]
            row['elapsedNs'] = row['complete']['totalNs'] - 1
            with self.assertRaisesRegex(ValueError, 'invalid elapsed time'):
                trial.summarize(data)
        row['elapsedNs'] = (row['samples'] - 1) * 1_500_000 - 1
        with self.assertRaisesRegex(ValueError, 'invalid elapsed time'):
            trial.summarize(data)

    def test_fixed_starts_reuse_the_sockets_and_account_for_skipped_slots(self):
        previous = self.matrix_metadata('rate-loop')
        data = self.saved('fixed-loop')
        for side in 'AB':
            self.assertEqual(previous['hashes'][side], data['hashes'][side])
        spec = trial.WORKLOADS['fixed-loop']
        self.assertEqual(trial.WORKLOADS['rate-loop']['cases'], spec['cases'])
        self.assertEqual(['fixed'], spec['flags'])
        self.assertEqual(2_000_000, spec['period_ns'])
        row = data['rows'][0]
        for invalid in (None, False, -1, row['elapsedNs'] // spec['period_ns'] + 1):
            row['skippedSlots'] = invalid
            with self.assertRaisesRegex(ValueError, 'invalid scheduled starts'):
                trial.summarize(data)

    def test_entry_comparison_changes_only_assembly_and_worker_deadline_handling(self):
        setup = self.matrix_metadata('entry-assembly')
        self.assertEqual(setup, self.matrix_metadata('entry-assembly', 'entry-assembly-repeat-2027-01-01'))
        baseline = self.matrix_metadata('group-text')['hashes']['B']
        for key in ('entry-reset', 'entry-plain'):
            data = self.matrix_metadata(key)
            for side in 'AB':
                self.assertEqual(setup['hashes'][side], data['hashes'][side])
        a, b = (setup['hashes'][side] for side in 'AB')
        for path, digest in baseline.items():
            self.assertEqual(digest, a[path])
        self.assertEqual({trial.TRANSPORT + 'DeadlineStage.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WebSocketEndpoint.java',
                          trial.TRANSPORT + 'PipelineAssembly.java'}, {key for key in a if a[key] != b[key]})
        self.assertEqual(['overlap'], trial.WORKLOADS['entry-assembly']['flags'])
        self.assertEqual(['overlap'], trial.WORKLOADS['entry-reset']['flags'])
        self.assertEqual(['writes', 'C'], trial.WORKLOADS['entry-plain']['flags'])

    def test_write_alarm_registration_and_socket_runs_compare_only_the_write_handler(self):
        trial_data = self.matrix_metadata('write-clock')
        self.assertEqual(trial_data, self.matrix_metadata('write-clock', 'write-clock-repeat-2027-01-01'))
        initial = self.matrix_metadata('entry-assembly')['hashes']['B']
        a, b = (trial_data['hashes'][s] for s in 'AB')
        self.assertEqual(initial, a)
        self.assertEqual(set(a), set(b))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WriteDeadline.java'},
                         {k for k in a if a[k] != b[k]})
        for key in ('clock-burst', 'clock-socket'):
            sockets = self.matrix_metadata(key)
            for side in 'AB':
                self.assertEqual(sockets['hashes'][side], trial_data['hashes'][side])
        self.assertEqual(['writes', 'C'], trial.WORKLOADS['clock-burst']['flags'])
        self.assertEqual({'single-8', 'pending-8', 'ready-8'},
                         set(trial.WORKLOADS['write-clock']['iterations']))

    def test_discarded_single_write_variant_used_the_same_settings(self):
        final = self.matrix_metadata('write-clock')
        folder = trial.ROOT / 'reports/performance-audit/write-clock-unified-2027-01-01'
        before = self.matrix_metadata('write-clock', folder.name)
        data = trial.parse_json('repeat', trial.privacy_check('repeat', (folder / 'repeat.json').read_bytes()))
        with redirect_stdout(StringIO()):
            trial.summarize(data)
        data.pop('rows')
        self.assertEqual(before, data)
        old = before['hashes'].pop('B')
        selected = final['hashes'].pop('B')
        self.assertEqual(before, final)
        self.assertEqual(set(old), set(selected))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'WriteDeadline.java'},
                         {k for k in old if old[k] != selected[k]})

    def test_ownership_checks_connect_factory_and_session_measurements(self):
        setup = self.matrix_metadata('owned-stages')
        self.assertEqual(setup, self.matrix_metadata('owned-stages', 'owned-stages-repeat-2027-01-01'))
        longer = self.matrix_metadata('owned-tail')
        self.assertEqual(['overlap-tail'], trial.WORKLOADS['owned-tail']['flags'])
        self.assertEqual(4096, trial.WORKLOADS['owned-tail']['samples'])
        for side in 'AB':
            self.assertEqual(setup['hashes'][side], longer['hashes'][side])
        preflight = self.matrix_metadata('echo-preflight')
        for side in 'AB':
            self.assertEqual(setup['hashes'][side], preflight['hashes'][side])
        path = trial.ROOT / 'reports/performance-audit/echo-identity-2027-01-01/paired.json'
        registry = trial.parse_json(path.name, trial.privacy_check(path.name, path.read_bytes()))
        echo = trial.BODY + 'EchoFactory.java'
        a, b = (setup['hashes'][side] for side in 'AB')
        self.assertEqual(set(a), set(b))
        self.assertEqual({trial.SERVER, echo, trial.TRANSPORT + 'PipelineAssembly.java'},
                         {key for key in a if a[key] != b[key]})
        for side in 'AB':
            variant = registry['hashes']['variants'][side]
            self.assertEqual(variant['jar'], setup['hashes'][side][trial.SERVER])
            self.assertEqual(variant['sources'][echo], setup['hashes'][side][echo])
        self.assertEqual(['overlap'], trial.WORKLOADS['owned-stages']['flags'])

    def test_control_frame_trials_keep_both_reset_deadlines_identical(self):
        data = self.matrix_metadata('control-reset')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.TRANSPORT + 'ControlFrames.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'InboundFrames.java', trial.TRANSPORT + 'OutboundFrames.java'},
                         {name for name in a if a[name] != b[name]})
        spec = trial.WORKLOADS['control-reset']
        self.assertEqual(['deadline'], spec['flags'])
        self.assertEqual([], spec['candidate_args'])
        self.assertEqual(trial.WORKLOADS['reset-limit']['cases'], spec['cases'])

    def test_timeout_counters_use_existing_session_controls(self):
        data = self.matrix_metadata('timeout-counts')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.TRANSPORT + 'ServerMetrics.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'OminiCatServer.java'},
                         {name for name in a if a[name] != b[name]})

    def test_yaml_comparison_keeps_both_files_unchanged(self):
        data = self.matrix_metadata('yaml')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'RuntimeConfig.java'},
                         {name for name in a if a[name] != b[name]})
        self.assertEqual({'config/demo.yaml', 'config/voice.yaml'},
                         {name for name in a if name.startswith('config/')})

    def test_server_capacity_uses_existing_session_controls(self):
        data = self.matrix_metadata('capacity')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.TRANSPORT + 'ServerCapacity.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'OminiCatServer.java'},
                         {name for name in a if a[name] != b[name]})

    def test_capacity_tail_reuses_the_short_trial_artifacts(self):
        short = self.matrix_metadata('capacity')
        self.assertEqual(short, self.matrix_metadata('capacity', 'capacity-repeat-2027-01-01'))
        same = self.matrix_metadata('idle-tail', 'capacity-tail-2027-01-01')
        for label in ('capacity-steady2', 'capacity-steady3'):
            self.assertEqual(same, self.matrix_metadata('idle-tail', f'{label}-2027-01-01'))
        self.assert_tail_build(short, same)

    def test_endpoint_repeats_swap_only_the_deployment_order(self):
        first = self.matrix_metadata('endpoint')
        self.assert_tail_build(first, self.matrix_metadata('idle-tail', 'endpoint-tail-2027-01-01'))
        reverse = self.matrix_metadata('drain-late', 'endpoint-reverse-drain-late-2027-01-01')
        self.assert_tail_build(reverse, self.matrix_metadata('idle-tail', 'endpoint-reverse-idle-tail-2027-01-01'))
        for field in ('host', 'javaArgs', 'compiled'):
            self.assertEqual(first[field], reverse[field])
        # The baseline collector does not have the new workload name.
        fixture = first['hashes']['fixture']
        other = reverse['hashes']['fixture']
        self.assertEqual(set(fixture), set(other))
        self.assertEqual({'scripts/paired_transport.py'}, {path for path in fixture if fixture[path] != other[path]})
        for old, new in ('AB', 'BA'):
            for path, digest in reverse['hashes'][new].items():
                self.assertEqual(first['hashes'][old][path], digest)

    def assert_tail_build(self, short, same):
        for field in ('host', 'javaArgs', 'compiled'):
            self.assertEqual(short[field], same[field])
        self.assertEqual(short['hashes']['fixture'], same['hashes']['fixture'])
        for side in 'AB':
            # The extended session workload pins a subset of the short trial sources.
            for path, digest in same['hashes'][side].items():
                self.assertEqual(short['hashes'][side][path], digest)

    def test_write_deadline_uses_the_same_jar_and_burst_controls(self):
        data = self.matrix_metadata('writes')
        self.assertEqual({'runtime', 'fixture'}, set(data['hashes']))
        self.assertIn(trial.TRANSPORT + 'WriteDeadline.java', data['hashes']['runtime'])
        self.assertEqual(('A', 'B', 'C'), trial.variants(trial.WORKLOADS['writes']))
        self.assertEqual(trial.WORKLOADS['flush']['cases'], trial.WORKLOADS['writes']['cases'])

    def test_server_endpoint_uses_existing_session_controls(self):
        data = self.matrix_metadata('endpoint')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.TRANSPORT + 'WebSocketEndpoint.java'}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'OminiCatServer.java'},
                         {name for name in a if a[name] != b[name]})

    def test_close_rechecks_hold_settings_and_all_artifacts_constant(self):
        for label in ('drain-completion', 'inbound-idle', 'inbound-idle-tail', 'ordered-idle', 'ordered-idle-tail'):
            with self.subTest(label=label):
                name = 'idle-tail' if label.endswith('-tail') else 'drain-late'
                self.assertEqual(self.matrix_metadata(name, f'{label}-2026-12-30'),
                                 self.matrix_metadata(name, f'{label}-repeat-2026-12-30'))

    def test_idle_trials_share_the_baseline_and_hold_both_builds_through_long_measurement(self):
        event = self.matrix_metadata('drain-late', 'inbound-idle-2026-12-30')
        selected = self.matrix_metadata('drain-late', 'ordered-idle-2026-12-30')
        self.assertEqual(event['hashes']['A'], selected['hashes']['A'])
        self.assertNotEqual(event['hashes']['B'][trial.SERVER], selected['hashes']['B'][trial.SERVER])
        for label, data in [('inbound-idle', event), ('ordered-idle', selected)]:
            with self.subTest(label=label):
                extended = self.matrix_metadata('idle-tail', f'{label}-tail-2026-12-30')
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
        data = self.saved('speech-pcm')
        for field, value in (('responses', 3), ('warmup', 64), ('samples', 128)):
            variant = copy.deepcopy(data)
            row = next(r for r in variant['rows'] if r['scenario'] == 'paced-3s' and r['side'] == 'B')
            self.assertNotEqual(value, row[field])
            row[field] = value
            with self.assertRaises(ValueError):
                trial.summarize(variant)

    def test_runtime_view_checks_different_render_and_http_sample_counts(self):
        data = self.saved('runtime-view')
        for case, count in [('render-1', 512), ('http-64', 8192)]:
            variant = copy.deepcopy(data)
            row = next(r for r in variant['rows'] if r['scenario'] == case)
            self.assertNotEqual(count, row['samples'])
            row['samples'] = count
            with self.assertRaises(ValueError):
                trial.summarize(variant)

    def test_audio_reader_checks_both_transcript_baselines(self):
        isolated = self.matrix_metadata('audio-turns')
        extra = self.matrix_metadata('extra-turns')
        self.assertEqual(isolated['hashes'], extra['hashes'])
        self.assertEqual(isolated['compiled'], extra['compiled'])
        combined = self.matrix_metadata('combined-turns')
        earlier = self.matrix_metadata('turn-decoding')
        audio = self.matrix_metadata('audio-socket')
        self.assertEqual(earlier['hashes']['A'], combined['hashes']['A'])
        self.assertEqual(combined['hashes']['B'], isolated['hashes']['B'])
        for side in 'AB':
            self.assertEqual(audio['hashes'][side][trial.SERVER], isolated['hashes'][side][trial.SERVER])
        self.assertEqual(combined['hashes']['fixture'], isolated['hashes']['fixture'])

    def test_media_repeat_preserves_the_artifacts_and_transport_settings(self):
        self.assertEqual(self.matrix_metadata('media-delivery', 'media-delivery-2027-01-02'),
                         self.matrix_metadata('media-delivery', 'media-repeat-2027-01-02'))

    def test_large_payload_and_control_messages_use_the_same_builds_in_both_trials(self):
        self.check_wire_builds('media-delivery', 'media-scan', {'InlineMedia', 'InboundFrames'})

    def test_repeated_evidence_uses_the_same_builds_in_both_trials(self):
        self.check_wire_builds('evidence-reports', 'evidence-wire', {'BundledFrames', 'FrameCodec', 'ResultOutput'})

    def check_wire_builds(self, transport, workload, changes):
        timing = self.matrix_metadata(transport, transport + '-2027-01-02')
        archive = trial.ROOT / 'reports/performance-audit' / (workload + '-2027-01-02') / 'paired.json'
        wire = trial.parse_json(workload, trial.privacy_check(workload, archive.read_bytes()))
        for side in 'AB':
            cost = wire['hashes']['variants'][side]
            server = timing['hashes'][side]
            self.assertEqual(cost['jar'], server[trial.SERVER])
            self.assertTrue(cost['sources'].items() <= server.items())
        old, new = (timing['hashes'][s] for s in 'AB')
        self.assertEqual(set(old), set(new))
        self.assertEqual({trial.SERVER} | {trial.TRANSPORT + name + '.java' for name in changes},
                         {name for name in old if old[name] != new[name]})

    def test_microphone_metadata_uses_the_same_builds_on_the_wire(self):
        timing = self.matrix_metadata('audio-socket')
        repeat = self.matrix_metadata('audio-socket', 'audio-repeat-2027-01-02')
        self.assertEqual(timing, repeat)
        control = self.matrix_metadata('audio-writes')
        for side in 'AB':
            self.assertEqual(timing['hashes'][side], control['hashes'][side])
        archive = trial.ROOT / 'reports/performance-audit/audio-fields-2027-01-02/paired.json'
        decode = trial.parse_json('decode', trial.privacy_check('decode', archive.read_bytes()))
        for side in 'AB':
            cost = decode['hashes']['variants'][side]
            server = timing['hashes'][side]
            self.assertEqual(cost['jar'], server[trial.SERVER])
            self.assertTrue(cost['sources'].items() <= server.items())
        old, new = (timing['hashes'][s] for s in 'AB')
        self.assertEqual({trial.TRANSPORT + 'PlainFields.java'}, set(new) - set(old))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'InlineMedia.java', trial.TRANSPORT + 'PlainTranscript.java'},
                         {name for name in old if old[name] != new[name]})

    def test_transcript_costs_and_turn_timings_share_both_builds(self):
        timing = self.matrix_metadata('turn-decoding')
        archive = trial.ROOT / 'reports/performance-audit/transcript-read-2027-01-02/paired.json'
        decode = trial.parse_json('decode', trial.privacy_check('decode', archive.read_bytes()))
        for side in 'AB':
            cost = decode['hashes']['variants'][side]
            server = timing['hashes'][side]
            self.assertEqual(cost['jar'], server[trial.SERVER])
            self.assertTrue(cost['sources'].items() <= server.items())
        old, new = (timing['hashes'][s] for s in 'AB')
        self.assertEqual({trial.TRANSPORT + 'PlainTranscript.java'}, set(new) - set(old))
        self.assertEqual({trial.SERVER, trial.TRANSPORT + 'InboundFrames.java'},
                         {name for name in old if old[name] != new[name]})

    def test_turn_timing_preserves_the_offline_builds_and_checks_cpu_roles(self):
        timed = self.saved('turn-timing')
        original = self.matrix_metadata('configured-long')
        for side in 'AB':
            self.assertEqual(original['hashes'][side], timed['hashes'][side])
        for key, value in [('clientNs', True), ('networkNs', -1), ('workerNs', 0),
                           ('compilationMs', -1), ('unexpected', 1)]:
            variant = copy.deepcopy(timed)
            variant['rows'][0]['counters'][key] = value
            with self.assertRaises(ValueError):
                trial.summarize(variant)

    def test_offline_matrix_rejects_configuration_drift(self):
        data = self.saved('configured')
        longer = self.matrix_metadata('configured-long')
        for side in 'AB':
            self.assertEqual(data['hashes'][side], longer['hashes'][side])
        self.assertEqual(8192, trial.WORKLOADS['configured-long']['samples'])
        for source in ('config/demo.yaml', 'config/studio.yaml', 'config/conversation.yaml'):
            variant = copy.deepcopy(data)
            variant['hashes']['A'][source] = '1' * 64
            with self.assertRaises(ValueError):
                trial.summarize(variant)

    def test_voice_uses_one_current_artifact_and_synthesis_peer(self):
        base = self.matrix_metadata('voice-base')
        modes = self.matrix_metadata('voice-chunks')
        self.assertEqual(base['hashes']['B'], modes['hashes']['runtime'])
        self.assertEqual(base['hashes']['fixture'], modes['hashes']['fixture'])
        self.assertEqual(base['compiled'], modes['compiled'])
        self.assertIn('SynthesisPeer.class', base['compiled'])
        self.assertNotEqual(base['hashes']['A']['config/voice.yaml'], base['hashes']['B']['config/voice.yaml'])
        data = self.saved('voice-chunks')
        for field, value in [('responses', 5), ('samples', 128), ('warmup', 48)]:
            stale = copy.deepcopy(data)
            row = next(r for r in stale['rows'] if r['scenario'] == 'delayed-5s' and r['side'] == 'B')
            row[field] = value
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                trial.summarize(stale)

    def test_speech_overlap_changes_only_the_explicit_queue_setting(self):
        default = self.matrix_metadata('speech-queue-off')
        overlap = self.matrix_metadata('speech-overlap')
        self.assertEqual(default['hashes']['B'], overlap['hashes']['runtime'])
        self.assertEqual(default['hashes']['fixture'], overlap['hashes']['fixture'])
        self.assertEqual(default['compiled'], overlap['compiled'])
        a, b = (default['hashes'][side] for side in 'AB')
        self.assertEqual({trial.SPEECH_QUEUE}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.SPEECH_FACTORY}, {name for name in a if a[name] != b[name]})

    def test_upstream_waits_keep_the_same_speech_queue_and_two_reply_boundaries(self):
        before = self.matrix_metadata('upstream-off')
        after = self.matrix_metadata('upstream-wait')
        self.assertEqual(before['hashes']['B'], after['hashes']['runtime'])
        self.assertEqual(before['hashes']['fixture'], after['hashes']['fixture'])
        self.assertEqual(before['compiled'], after['compiled'])
        a, b = (before['hashes'][side] for side in 'AB')
        self.assertEqual(set(a), set(b))
        self.assertEqual({trial.SERVER, *trial.UPSTREAM}, {name for name in a if a[name] != b[name]})
        broken = copy.deepcopy(self.saved('upstream-wait'))
        for row in broken['rows']:
            if row['scenario'] == 'gap-5000-chat':
                row['responses'] = 54
                break
        with self.assertRaisesRegex(ValueError, 'workload'):
            trial.summarize(broken)

    def test_queue_deadlines_leave_queue_sizes_and_body_budgets_fixed(self):
        before = self.matrix_metadata('queue-deadline-off')
        after = self.matrix_metadata('queue-deadline')
        self.assertEqual(before['hashes']['B'], after['hashes']['runtime'])
        self.assertEqual(before['hashes']['fixture'], after['hashes']['fixture'])
        self.assertEqual(before['compiled'], after['compiled'])
        a, b = (before['hashes'][side] for side in 'AB')
        self.assertEqual(set(trial.TIMER_FILES), set(b) - set(a))
        self.assertEqual({trial.SERVER, *trial.QUEUE_TIMING}, {name for name in a if a[name] != b[name]})

    def test_first_speech_verifies_the_same_four_pcm_packets_and_text(self):
        control = self.matrix_metadata('first-speech-off')
        both = self.matrix_metadata('first-speech')
        self.assertEqual(control['hashes']['B'], both['hashes']['runtime'])
        self.assertEqual(control['hashes']['fixture'], both['hashes']['fixture'])
        self.assertEqual(control['compiled'], both['compiled'])
        a, b = (control['hashes'][side] for side in 'AB')
        self.assertEqual({trial.SPEECH_TURN}, set(b) - set(a))
        self.assertEqual({trial.SERVER, trial.SPEECH_FACTORY}, {name for name in a if a[name] != b[name]})
        bad = copy.deepcopy(self.saved('first-speech'))
        bad['rows'][-1]['responses'] = 5
        with self.assertRaisesRegex(ValueError, 'workload'):
            trial.summarize(bad)

    def test_shipped_examples_compare_both_yaml_files_on_one_artifact(self):
        metadata = self.matrix_metadata('streaming-example')
        runtime = metadata['hashes']['runtime']
        self.assertNotEqual(runtime['config/voice.yaml'], runtime[trial.STREAMING_EXAMPLE])
        data = self.saved('streaming-example')
        pairs = [r for r in data['rows'] if r['scenario'] == 'example-pair-paced-5s']
        self.assertEqual({('A', 10), ('B', 508)}, {(r['side'], r['responses']) for r in pairs})
        bad = copy.deepcopy(data)
        del bad['hashes']['runtime'][trial.STREAMING_EXAMPLE]
        with self.assertRaisesRegex(ValueError, 'source or artifact'):
            trial.summarize(bad)

    def test_microphone_write_control_validates_both_clock_boundaries(self):
        normal = self.matrix_metadata('mic-socket')
        controls = self.matrix_metadata('mic-writes')
        for side in 'AB':
            self.assertEqual(normal['hashes'][side], controls['hashes'][side])
        self.assertTrue(normal['hashes']['fixture'].items() <= controls['hashes']['fixture'].items())
        for field in ('sendNs', 'uploadNs'):
            for wrong in (0, -1, 2**62, True):
                data = self.saved('mic-writes')
                data['rows'][0]['counters'][field] = wrong
                with self.assertRaisesRegex(ValueError, 'microphone timing'):
                    trial.summarize(data)

    def test_microphone_uses_identical_streaming_options_and_replies(self):
        data = self.saved('mic-socket')
        a, b = (data['hashes'][side] for side in 'AB')
        self.assertEqual({trial.SERVER, *trial.MIC_INGRESS}, {path for path in a if a[path] != b[path]})
        self.assertEqual(a[trial.STREAMING_EXAMPLE], b[trial.STREAMING_EXAMPLE])
        data['rows'][0]['responses'] = 5
        with self.assertRaisesRegex(ValueError, 'workload'):
            trial.summarize(data)
