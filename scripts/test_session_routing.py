"""Matched builds and coverage of the session routing controls."""
from contextlib import redirect_stdout
import copy
from io import StringIO
import unittest

import paired_workload as workload
import session_admission as probe


class SessionRoutingEvidenceTest(unittest.TestCase):
    def test_queued_and_single_request_trials_use_the_same_builds(self):
        folder = probe.ROOT / 'reports/performance-audit/session-routing-2026-12-30'

        def read(name):
            return probe.parse_json(name, probe.privacy_check(name, (folder / name).read_bytes()))

        for label, matrix in [('paired', 'admission'), ('eager', 'eager-admission')]:
            control = read(label + '.json')
            timed = read(matrix + '.json')
            with redirect_stdout(StringIO()):
                probe.summarize(timed)
            self.assertEqual('routing', control['workload'])
            self.assertEqual(timed['probeSha256'], control['hashes']['probe'])
            for side in 'AB':
                self.assertEqual(timed['variants'][side]['PipelineSession.java'],
                                 control['hashes']['variants'][side]['sources'][probe.SESSION])
        for key in ['baseCommit', 'fixtureSourceSha256', 'host', 'settings', 'scenarios', 'forkOrder']:
            self.assertEqual(read('admission.json')[key], read('eager-admission.json')[key])

    @staticmethod
    def read_pair(label):
        folder = workload.ROOT / 'reports/performance-audit'

        path = folder / (label + '-2026-12-30') / 'paired.json'
        data = workload.parse_json(label, workload.privacy_check(label, path.read_bytes()))
        with redirect_stdout(StringIO()):
            workload.summarize(data)
        return data

    def test_reset_observer_control_uses_the_same_server_artifacts(self):
        kernel = self.read_pair('reset-overhead')
        self.assertEqual('release', kernel['workload'])
        path = workload.ROOT / 'reports/performance-audit/reset-deadline-2026-12-30/paired.json'
        transport = workload.parse_json('reset deadline', workload.privacy_check('reset deadline', path.read_bytes()))
        self.assertEqual('reset-limit', transport['workload'])
        for side in 'AB':
            variant = kernel['hashes']['variants'][side]
            self.assertEqual(variant['jar'], transport['hashes'][side][workload.SERVER])
            self.assertEqual(variant['sources'][probe.SESSION], transport['hashes'][side][probe.SESSION])

    def test_release_cases_pin_both_artifacts_and_the_earlier_reset_control(self):
        current = self.read_pair('release-batch')
        callbacks = self.read_pair('release-callback')
        cumulative = self.read_pair('release-total')
        earlier = self.read_pair('async-releases')
        for result, key in [(current, 'release'), (callbacks, 'callback'), (cumulative, 'cancel-cycle')]:
            self.assertEqual(key, result['workload'])
            self.assertEqual(current['hashes']['probe'], result['hashes']['probe'])
            self.assertEqual(current['hashes']['variants']['B']['jar'], result['hashes']['variants']['B']['jar'])
            for field in ('host', 'heap', 'args'):
                self.assertEqual(current[field], result[field])
        self.assertEqual(current['hashes']['fixture'], cumulative['hashes']['fixture'])
        self.assertEqual(earlier['hashes']['fixture'], cumulative['hashes']['fixture'])
        self.assertEqual(earlier['hashes']['variants']['A'], cumulative['hashes']['variants']['A'])
        new = current['hashes']['variants']
        for side in 'AB':
            self.assertEqual(new[side]['jar'], callbacks['hashes']['variants'][side]['jar'])
        for path, hash_a in new['A']['sources'].items():
            self.assertEqual(path.endswith('/PipelineSession.java'), hash_a != new['B']['sources'][path])

    def test_resets_compare_the_pre_retirement_runtime_to_session_routing(self):
        control = self.read_pair('async-releases')
        repeated = self.read_pair('session-releases')
        routing = self.read_pair('session-routing')
        longer = self.read_pair('session-warmup')
        self.assertEqual('routing-steady', longer['workload'])
        self.assertEqual(routing['hashes'], longer['hashes'])
        self.assertEqual(routing['host'], longer['host'])
        self.assertEqual(routing['heap'], longer['heap'])
        self.assertEqual('cancel-cycle', repeated['workload'])
        self.assertEqual(control['hashes']['fixture'], repeated['hashes']['fixture'])
        self.assertEqual(control['hashes']['variants']['A'], repeated['hashes']['variants']['A'])
        self.assertEqual(routing['hashes']['probe'], repeated['hashes']['probe'])
        self.assertEqual(routing['hashes']['variants']['B']['jar'], repeated['hashes']['variants']['B']['jar'])

    def test_routing_trials_share_baseline_and_isolate_ownership_and_waiting(self):
        audit = workload.ROOT / 'reports/performance-audit'

        def read(group, name):
            path = audit / ('session-' + group + '-2026-12-30') / (name + '.json')
            data = workload.parse_json(name, workload.privacy_check(name, path.read_bytes()))
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            return data

        builds = {name: read('routing', name)['hashes'] for name in ('first', 'owner', 'eager', 'paired')}
        for group in ('routing', 'warmup', 'releases'):
            runs = [read(group, name) for name in builds]
            for data, hashes in zip(runs, builds.values(), strict=True):
                for key in ['workload', 'host', 'heap', 'args']:
                    self.assertEqual(runs[0][key], data[key])
                self.assertEqual(runs[0]['hashes']['variants']['A']['sources'], data['hashes']['variants']['A']['sources'])
                self.assertEqual(runs[0]['hashes']['fixture'], data['hashes']['fixture'])
                self.assertEqual(hashes['probe'], data['hashes']['probe'])
                self.assertEqual(hashes['variants']['B']['jar'], data['hashes']['variants']['B']['jar'])
            self.assertEqual(runs[0]['hashes']['variants']['A'], runs[1]['hashes']['variants']['A'])
            self.assertEqual(runs[2]['hashes']['variants']['A'], runs[3]['hashes']['variants']['A'])
            if group == 'releases':
                self.assertEqual(runs[0]['hashes']['variants']['A'], runs[2]['hashes']['variants']['A'])
            for left, right, changed in zip(runs[:-1], runs[1:],
                                            ['Pipeline', 'PipelineSession', 'PipelineSession'], strict=True):
                earlier = left['hashes']['variants']['B']['sources']
                later = right['hashes']['variants']['B']['sources']
                self.assertEqual({workload.CORE + changed + '.java'},
                                 {path for path in earlier if earlier[path] != later[path]})

    def test_longer_one_slot_replays_hold_both_runtime_and_probe_constant(self):
        folder = probe.ROOT / 'reports/performance-audit/session-routing-2026-12-30'

        def read(name):
            return probe.parse_json(name, probe.privacy_check(name, (folder / name).read_bytes()))

        for prefix in ('', 'eager-'):
            initial = read(prefix + 'admission.json')
            extended = read(prefix + 'sustained.json')
            with self.assertRaises(ValueError):
                probe.summarize(extended)
            with self.assertRaises(ValueError):
                probe.summarize(initial, cases=probe.SUSTAINED)
            with redirect_stdout(StringIO()):
                probe.summarize(extended, cases=probe.SUSTAINED)
            for key in initial.keys() - {'rows', 'scenarios'}:
                self.assertEqual(initial[key], extended[key])

    def test_intermediate_controls_use_the_matching_build(self):
        import paired_session_setup as setup
        import paired_session_worker as owner
        folder = workload.ROOT / 'reports/performance-audit/session-routing-2026-12-30'
        for label in ('owner', 'eager'):
            paired = owner.read(folder / (label + '.json'))
            with redirect_stdout(StringIO()):
                setup.summarize(setup.read(folder / (label + '-setup.json')), paired)
                owner.summarize(owner.read(folder / (label + '-worker.json')), paired)
                owner.summarize(owner.read(folder / (label + '-burst.json')), paired, owner.BURST)

    def test_bursts_validate_every_depth_and_worker_counter(self):
        import paired_session_worker as owner
        folder = workload.ROOT / 'reports/performance-audit/session-routing-2026-12-30'
        paired = owner.read(folder / 'paired.json')
        observed = owner.read(folder / 'burst.json')
        with redirect_stdout(StringIO()):
            owner.summarize(observed, paired, owner.BURST)
        for change in [lambda d: d['rows'].pop(),
                       lambda d: d['rows'][0]['samples'][0].update(depth=16),
                       lambda d: d['rows'][10]['samples'][1].update(cpu=0),
                       lambda d: d['rows'][17]['samples'][2].update(count=524287),
                       lambda d: d['rows'][26]['samples'][3].update(elapsed=1.5),
                       lambda d: d.update(probe=owner.WORKER)]:
            modified = copy.deepcopy(observed)
            change(modified)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                owner.summarize(modified, paired, owner.BURST)

    def test_worker_cost_includes_all_frame_counts_on_the_same_runtime(self):
        import paired_session_worker as owner
        folder = workload.ROOT / 'reports/performance-audit/session-routing-2026-12-30'
        paired = owner.read(folder / 'paired.json')
        observed = owner.read(folder / 'worker.json')
        with redirect_stdout(StringIO()):
            owner.summarize(observed, paired)
        for change in [lambda d: d['rows'][0]['samples'].pop(),
                       lambda d: d['rows'][0]['samples'][0].update(frames=1),
                       lambda d: d['rows'][2]['samples'][6].update(bytes=0),
                       lambda d: d['rows'][6]['samples'][8].update(sessions=99),
                       lambda d: d['hashes']['variants']['A'].update(jar='0' * 64),
                       lambda d: d['compiled'].clear()]:
            modified = copy.deepcopy(observed)
            change(modified)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                owner.summarize(modified, paired)

    def test_direct_route_uses_the_same_deployments_for_build_setup_and_invocation(self):
        import paired_session_setup as setup
        audit = workload.ROOT / 'reports/performance-audit'
        folder = audit / 'route-build-2027-01-02'
        built = setup.read(folder / 'paired.json')
        repeat = setup.read(audit / 'route-steady-2027-01-02/paired.json')
        sizes = setup.read(audit / 'route-sizes-2027-01-02/paired.json')
        routes = setup.read(audit / 'route-direct-2027-01-02/paired.json')
        for name, data in (('builder', built), ('builder-steady', repeat),
                           ('builder-sizes', sizes), ('direct-route', routes)):
            self.assertEqual(name, data['workload'])
            with redirect_stdout(StringIO()):
                workload.summarize(data)
            for key in ('host', 'heap'):
                self.assertEqual(built[key], data[key])
            self.assertEqual(built['hashes']['probe'], data['hashes']['probe'])
            for side in ('A', 'B'):
                base = built['hashes']['variants'][side]
                current = data['hashes']['variants'][side]
                self.assertEqual(base['jar'], current['jar'])
                self.assertLessEqual(base['sources'].items(), current['sources'].items())
        self.assertEqual(built['hashes'], repeat['hashes'])
        self.assertEqual(built['hashes'], sizes['hashes'])
        self.assertEqual(7, len(workload.WORKLOADS['direct-route']['scenarios']))
        record = setup.read(folder / 'setup.json')
        with redirect_stdout(StringIO()):
            setup.summarize(record, built)
        with self.assertRaises(ValueError):
            setup.summarize(record, routes)

    def test_setup_rejects_a_different_construction_revision(self):
        import paired_session_setup as setup
        audit = workload.ROOT / 'reports/performance-audit'
        folder = audit / 'pipeline-build-2026-12-30'
        built = setup.read(folder / 'paired.json')
        repeat = setup.read(audit / 'pipeline-steady-2026-12-30/paired.json')
        self.assertEqual('builder-steady', repeat['workload'])
        with redirect_stdout(StringIO()):
            workload.summarize(repeat)
        for key in ('hashes', 'host', 'heap'):
            self.assertEqual(built[key], repeat[key])

        other = setup.read(audit / 'session-routing-2026-12-30' / 'paired.json')
        record = setup.read(folder / 'setup.json')
        setup.summarize(record, built)
        with self.assertRaises(ValueError):
            setup.summarize(record, other)
        with self.assertRaises(ValueError):
            setup.summarize(dict(record, includeBuild=False), built)
        with self.assertRaises(ValueError):
            setup.summarize(record, dict(built, workload='prompt'))

    def test_session_setup_matches_the_routing_builds(self):
        import paired_session_setup as startup
        folder = workload.ROOT / 'reports/performance-audit/session-routing-2026-12-30'
        paired = startup.read(folder / 'paired.json')
        opening = startup.read(folder / 'setup.json')
        with redirect_stdout(StringIO()):
            startup.summarize(opening, paired)
        for change in [lambda d: d['rows'][0]['samples'].pop(),
                       lambda d: d['rows'][1]['samples'][0].update(callerBytes=0),
                       lambda d: d['rows'][4]['samples'][1].update(joinedNs=1),
                       lambda d: d['hashes']['variants']['B'].update(jar='0' * 64)]:
            data = copy.deepcopy(opening)
            change(data)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                startup.summarize(data, paired)
