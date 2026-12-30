#!/usr/bin/env python3
"""Produce bounded, numeric deep-validation evidence from a completed sustained run."""
import json
import pathlib
import shutil
import sys
import re


def leak_warnings(path):
    """Require the local server's readiness marker. Only the count leaves this function."""
    if not path.is_file():
        return None
    starts = warnings = 0
    with path.open(errors='replace') as log:
        for line in log:
            starts += line.startswith('VALIDATION_READY ')
            warnings += 'LEAK:' in line
    return warnings if starts == 1 else None


def progress_checks(result, criteria):
    persistent = result['persistentClients']
    churn = result['churnClients']
    counts = result['measuredFramesPerClient']
    seconds = result['requestedMeasuredSeconds']
    minimum = seconds * criteria['minimumSuccessfulFramesPerPersistentClientPerSecond']
    correct_size = len(counts) == persistent + churn
    valid = correct_size and all(type(n) is int and n > 0 for n in counts)
    return {
        'measuredDuration': result['measuredSeconds'] >= seconds >= criteria['measuredSeconds'],
        'warmupDuration': result['warmupSeconds'] >= criteria['warmupSeconds'],
        'clientCounts': persistent == criteria['persistentClients'] and churn == criteria['churnClients'],
        'allClientsProgressed': (result['allClientsProgressed'] is True and valid
                                 and all(n >= minimum for n in counts[:persistent])),
        'clientConservation': (valid and sum(counts[:persistent]) == result['steadyLatency']['count']
                               and sum(counts[persistent:]) == result['churnLatency']['count'])}


def assess(result, criteria, warnings):
    before, after = result['afterWarmupFullGc'], result['afterDrainFullGc']
    comparison = {}
    for key in ('heapUsedBytes', 'directBufferBytes', 'nettyDirectBytes', 'openFileDescriptors',
                'platformThreads', 'loadedClasses'):
        if any(type(endpoint.get(key)) is not int or endpoint[key] < 0 for endpoint in (before, after)):
            raise ValueError(f'missing or invalid resource counter: {key}')
        comparison[key] = {'afterWarmup': before[key], 'afterDrain': after[key], 'delta': after[key] - before[key]}
    kinds = result['validatedFramesByType']
    gauges = result['drainedMetrics']
    checks = {
        **progress_checks(result, criteria),
        'zeroUnexpectedFailures': result['failures'] == criteria['unexpectedFailures'],
        'allFrameTypesExercised': all(kinds.get(kind, 0) > 0 for kind in criteria['requiredPositiveFrameTypes']),
        'frameTypeConservation': sum(kinds.values()) == result['measuredFrames'],
        'latencyCountConservation': (result['steadyLatency']['count'] + result['churnLatency']['count']
                                     == result['measuredFrames']),
        'resourcesDrained': all(re.findall(r'(?m)^ominicat_' + re.escape(name) + r' (\S+)$', gauges) == ['0']
                                for name in criteria['postDrainZeroGauges']),
        'nettyLeakWarnings': warnings is not None and warnings <= criteria['nettyLeakWarnings'],
        'retainedHeapGrowth': comparison['heapUsedBytes']['delta'] <= criteria['maximumPostFullGcHeapGrowthBytes'],
        'directMemoryGrowth': comparison['nettyDirectBytes']['delta'] <= criteria['maximumPostDrainNettyDirectGrowthBytes'],
        'descriptorGrowth': comparison['openFileDescriptors']['delta'] <= criteria['maximumPostDrainDescriptorGrowth'],
        'platformThreadGrowth': comparison['platformThreads']['delta'] <= criteria['maximumPostDrainPlatformThreadGrowth']}
    return {'runtime': {key: before[key] for key in ('javaVersion', 'workerBackend', 'heapMaxBytes')},
            'workload': {key: result[key] for key in ('measuredSeconds', 'requestedMeasuredSeconds',
                                                     'warmupSeconds', 'persistentClients', 'churnClients')},
            'frames': result['measuredFrames'], 'frameTypes': kinds,
            'newConnections': result['newMeasuredConnections'], 'failures': result['failures'],
            'allClientsProgressed': checks['allClientsProgressed'], 'nettyLeakWarnings': warnings,
            'steadyLatency': result['steadyLatency'], 'churnLatency': result['churnLatency'],
            'postGcResourceComparison': comparison, 'drainedMetrics': gauges,
            'checks': checks, 'allCriteriaPassed': all(checks.values())}


def main(source, destination, criteria_path=None):
    root = pathlib.Path(source)
    target = pathlib.Path(destination)
    target.mkdir(parents=True, exist_ok=True)
    result = json.loads((root / 'result.json').read_text())
    samples = [json.loads(line) for line in (root / 'samples.jsonl').read_text().splitlines() if line]
    criteria_file = pathlib.Path(criteria_path) if criteria_path else pathlib.Path(__file__).with_name('soak-criteria.json')
    criteria = json.loads(criteria_file.read_text())
    summary = assess(result, criteria, leak_warnings(root / 'server.log'))
    if criteria_file.resolve() != (target / 'soak-criteria.json').resolve():
        shutil.copyfile(criteria_file, target / 'soak-criteria.json')
    comparison = summary['postGcResourceComparison']
    (target / 'soak-summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    # Samples contain public metric names and numeric synthetic-workload observations only.
    shutil.copyfile(root / 'samples.jsonl', target / 'soak-samples.jsonl')
    try:
        import matplotlib
        matplotlib.use('Agg')
        import matplotlib.pyplot as plt
    except ImportError:
        raise SystemExit('Install matplotlib in a separate validation environment to generate resource plots')
    plt.rcParams.update({'font.size': 10, 'axes.spines.top': False, 'axes.spines.right': False,
                         'figure.facecolor': '#f8f8f4', 'axes.facecolor': '#f8f8f4'})
    x = [sample['elapsedSeconds'] / 60 for sample in samples]
    fig, axes = plt.subplots(2, 2, figsize=(12, 7), constrained_layout=True)
    for key, label in [('heapUsedBytes', 'Heap used'), ('nettyDirectBytes', 'Netty direct')]:
        axes[0, 0].plot(x, [sample['runtime'][key] / 1024**2 for sample in samples], label=label)
    axes[0, 0].axhline(summary['runtime']['heapMaxBytes'] / 1024**2, color='#a33', linewidth=.7, linestyle='--', label='Heap limit')
    axes[0, 0].set(ylabel='MiB', title='Memory during sustained traffic'); axes[0, 0].legend()
    for key, label in [('openFileDescriptors', 'Open file descriptors'), ('platformThreads', 'Platform threads')]:
        axes[0, 1].plot(x, [sample['runtime'][key] for sample in samples], label=label)
    axes[0, 1].set(title='Server resource counts', ylabel='Count'); axes[0, 1].legend()
    axes[1, 0].plot(x, [sample['latency']['p99MicrosUpperBound'] / 1000 for sample in samples], color='#286060')
    axes[1, 0].set(ylabel='Milliseconds', title='Cumulative successful-frame p99 bucket upper bound')
    rates = [0] + [(b['frames'] - a['frames']) / max(.001, b['elapsedSeconds'] - a['elapsedSeconds']) for a, b in zip(samples, samples[1:])]
    axes[1, 1].plot(x, rates, color='#52613c'); axes[1, 1].set(ylabel='Validated frames/s', title='Rate-limited workload progress')
    for axis in axes.flat:
        axis.set_xlabel('Measured minutes'); axis.grid(alpha=.2)
    fig.suptitle('OminiCat constrained-memory mixed-media soak', fontsize=15)
    fig.savefig(target / 'soak-resources.svg'); fig.savefig(target / 'soak-resources.png', dpi=160); plt.close(fig)
    print(json.dumps({'frames': summary['frames'], 'connections': summary['newConnections'], 'failures': summary['failures'],
                      'minutes': summary['workload']['measuredSeconds'] / 60, 'resourceComparison': comparison}, indent=2))
    if not summary['allCriteriaPassed']:
        raise SystemExit('One or more predeclared soak criteria failed; inspect soak-summary.json')


if __name__ == '__main__':
    if len(sys.argv) not in (3, 4):
        raise SystemExit('Usage: summarize.py source-run-directory published-report-directory [criteria.json]')
    main(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) == 4 else None)
