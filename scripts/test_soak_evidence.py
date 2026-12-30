import json
from pathlib import Path
import tempfile
import unittest

from validation import summarize


ROOT = Path(__file__).resolve().parents[1]


def fixture(criteria):
    clients, churn = criteria['persistentClients'], criteria['churnClients']
    seconds = criteria['measuredSeconds']
    floor = seconds * criteria['minimumSuccessfulFramesPerPersistentClientPerSecond']
    stats = dict(javaVersion='17', workerBackend='platform', heapMaxBytes=128 * 1024**2, heapUsedBytes=100,
                 directBufferBytes=30, nettyDirectBytes=20, openFileDescriptors=10, platformThreads=5, loadedClasses=55)
    frames = clients * floor + churn
    kinds = {name: 1 for name in criteria['requiredPositiveFrameTypes']}
    kinds['text'] += frames - len(kinds)
    metrics = '\n'.join('ominicat_' + name + ' 0' for name in criteria['postDrainZeroGauges'])
    return dict(measuredSeconds=seconds + 0.1, requestedMeasuredSeconds=seconds, warmupSeconds=criteria['warmupSeconds'],
                persistentClients=clients, churnClients=churn, allClientsProgressed=True,
                measuredFramesPerClient=[floor] * clients + [1] * churn, measuredFrames=frames, failures=0,
                validatedFramesByType=kinds, newMeasuredConnections=churn, drainedMetrics=metrics,
                afterWarmupFullGc=stats, afterDrainFullGc=stats.copy(),
                steadyLatency={'count': clients * floor}, churnLatency={'count': churn})


class SoakEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.criteria = json.loads((ROOT / 'validation/java17-soak-criteria.json').read_bytes())
        self.result = fixture(self.criteria)

    def reject(self, check, warnings=0):
        summary = summarize.assess(self.result, self.criteria, warnings)
        self.assertFalse(summary['checks'][check])
        self.assertFalse(summary['allCriteriaPassed'])

    def test_matching_profiles_use_observed_heap_limit(self):
        for file in ('java17-soak-criteria.json', 'soak-criteria.json'):
            criteria = json.loads((ROOT / 'validation' / file).read_bytes())
            result = fixture(criteria)
            summary = summarize.assess(result, criteria, 0)
            self.assertTrue(summary['allCriteriaPassed'])
            self.assertEqual(summary['runtime']['heapMaxBytes'], 128 * 1024**2)

    def test_small_run_cannot_certify_the_full_workload(self):
        self.result = fixture(dict(self.criteria, persistentClients=4, warmupSeconds=2))
        self.reject('clientCounts')
        self.reject('warmupDuration')
        self.result = fixture(dict(self.criteria, churnClients=2))
        self.reject('clientCounts')
        self.result = fixture(dict(self.criteria, measuredSeconds=1))
        self.result['measuredSeconds'] = self.criteria['measuredSeconds']
        self.reject('measuredDuration')

    def test_progress_flag_cannot_hide_a_slow_or_missing_worker(self):
        progress = self.result['measuredFramesPerClient']
        progress[0] -= 1
        progress[1] += 1
        self.reject('allClientsProgressed')
        progress[0] += 1
        progress[1] -= 1
        progress[-1] = 0
        progress[-2] += 1
        self.reject('allClientsProgressed')
        progress.pop()
        self.reject('allClientsProgressed')

    def test_latency_and_client_totals_must_agree_per_group(self):
        self.result['steadyLatency']['count'] -= 1
        self.result['churnLatency']['count'] += 1
        self.reject('clientConservation')

    def test_unknown_leaks_duplicate_gauges_and_missing_counters_are_not_zero(self):
        self.reject('nettyLeakWarnings', warnings=None)
        self.reject('nettyLeakWarnings', warnings=1)
        self.result['drainedMetrics'] += '\nominicat_active_sessions 1'
        self.reject('resourcesDrained')
        self.result['afterDrainFullGc'].pop('openFileDescriptors')
        with self.assertRaisesRegex(ValueError, 'openFileDescriptors'):
            summarize.assess(self.result, self.criteria, 0)

    def test_count_warnings_only_for_one_identified_run(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'server.log'
            self.assertIsNone(summarize.leak_warnings(path))
            path.write_text('unrelated\n')
            self.assertIsNone(summarize.leak_warnings(path))
            ready = 'VALIDATION_READY port=18081 pid=100\n'
            path.write_text(ready)
            self.assertEqual(summarize.leak_warnings(path), 0)
            path.write_text(ready + 'SEVERE: LEAK: unreleased buffer\n')
            self.assertEqual(summarize.leak_warnings(path), 1)
            path.write_text(ready * 2)
            self.assertIsNone(summarize.leak_warnings(path))
