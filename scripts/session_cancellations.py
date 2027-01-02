#!/usr/bin/env python3
"""Measure interruption, reset, reply and registration with live callbacks held through the new reply."""
import argparse
from functools import partial
import json
from pathlib import Path
import statistics

from package_profiles import parse_json, privacy_check
from session_admission import ROOT, RUNTIMES, collect, paired_fingerprints, schedule, verify_pair, verify_setup

INITIAL = 'fbfa5b05087ab76dcefd14d76c42aabc631a9540'
SOURCE = 'ominicat-core/src/main/java/io/ominicat/core/'
BENCH = 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/'
ENTRY = 'io.ominicat.benchmarks.CancellationBurstProbe'
COLUMNS = ['capacity', 'stride', 'early', 'warmup', 'count']
CASES = [[1, 1, -1, 2048, 4096], [256, 1, -1, 2048, 4096], [512, 1, -1, 1024, 2048],
         [8192, 1, -1, 128, 512], [8193, 1, -1, 128, 512],
         [65536, 1, -1, 32, 128], [65536, 256, -1, 32, 128], [65536, 0, -1, 32, 128],
         [262144, 1, -1, 16, 64], [1000000, 1, -1, 12, 36],
         [256, 1, 128, 2048, 4096], [65536, 1, 32768, 32, 128], [1000000, 1, 500000, 12, 36]]
PROBES = [BENCH + 'CancellationBurstProbe.java', BENCH + 'DirectStateProbe.java',
          'scripts/session_cancellations.py', 'scripts/session_admission.py']
SHARED = [SOURCE + name + '.java' for name in ('Frame', 'Pipeline', 'SessionQueue', 'AsyncProcessor',
                                                'SessionOptions', 'WorkerThreads', 'AsyncEmitter',
                                                'SynchronousSink', 'EnvelopeProcessor')]
SESSION = SOURCE + 'PipelineSession.java'
SOURCES = {'A': [*SHARED, SESSION], 'B': [*SHARED, SESSION, SOURCE + 'CancellationActions.java']}
ORIGINAL = {'A': [p for p in SOURCES['A'] if p != SOURCE + 'SessionQueue.java'], 'B': SOURCES['B']}
CHANGES = {SOURCE + name + '.java' for name in ('Frame', 'Pipeline', 'PipelineSession', 'WorkerThreads',
                                                'SynchronousSink', 'EnvelopeProcessor')}
TIMES = ('completion', 'caller', 'reset', 'replacement', 'cycle')


def fingerprints(roots, *, initial=False):
    return paired_fingerprints(roots, PROBES, ORIGINAL if initial else SOURCES)


def validate(data, feature, *, initial=False):
    verify_setup(data, feature, entry=ENTRY, columns=COLUMNS, cases=CASES)
    if initial != (data['baseCommit'] == INITIAL):
        raise ValueError('unexpected cancellation baseline')
    verify_pair(data, PROBES, ORIGINAL if initial else SOURCES, CHANGES if initial else {SESSION})
    metrics = {'cpuNs', 'allocatedBytes', *(key + suffix for key in TIMES for suffix in ('Ns', 'P99Ns'))}
    for row, (block, fork, side, case) in zip(data['rows'], schedule(CASES), strict=True):
        capacity, stride, early, warmup, count = case
        actions = 0 if stride == 0 else 1 + (capacity - 1) // stride - int(early >= 0)
        expected = dict(block=block, fork=fork, variant=side, **dict(zip(COLUMNS, case)), actions=actions,
                        replies=warmup + count)
        if (set(row) != set(expected) | metrics or any(type(row[k]) is not type(v) or row[k] != v
                                                       for k, v in expected.items())):
            raise ValueError('wrong cancellation order, release count or replacement count')
        absent = {'completionNs', 'completionP99Ns'} if early < 0 else set()
        if (any(type(row[k]) is not int or row[k] != 0 for k in absent)
                or any(type(row[k]) is not int or not 0 < row[k] < 2**63 for k in metrics - absent)
                or any(row[key + 'Ns'] > row[key + 'P99Ns'] for key in TIMES)):
            raise ValueError('invalid distribution or cost')
        # The worker can enter the reset hook before the caller has returned.
        for suffix in ('Ns', 'P99Ns'):
            if not (max(row['caller' + suffix], row['reset' + suffix])
                    <= row['replacement' + suffix] <= row['cycle' + suffix]):
                raise ValueError('impossible order of milestones')


def summarize(data, feature, *, initial=False):
    validate(data, feature, initial=initial)
    for capacity, stride, early, _, count in CASES:
        print(capacity, stride, early)
        for key in [*(t + suffix for t in TIMES for suffix in ('Ns', 'P99Ns')), 'cpuNs', 'allocatedBytes']:
            divisor = count if key in ('cpuNs', 'allocatedBytes') else 1
            a, b = ([r[key] / divisor for r in data['rows'] if r['variant'] == side
                     and (r['capacity'], r['stride'], r['early']) == (capacity, stride, early)] for side in 'AB')
            print(f'  {key} {statistics.mean(a):.2f} -> {statistics.mean(b):.2f}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--collect', type=Path, metavar='BASELINE')
    parser.add_argument('--java', type=int, choices=RUNTIMES, default=17)
    parser.add_argument('--initial', action='store_true', help='compare against the original distribution')
    args = parser.parse_args()
    if args.collect:
        if args.file.exists():
            parser.error('refusing to overwrite existing results')
        report = collect(args.collect.resolve(), args.java, cases=CASES, entry=ENTRY,
                         columns=COLUMNS, identify=partial(fingerprints, initial=args.initial))
        raw = (json.dumps(report, indent=2) + '\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('cancellations', privacy_check('cancellations', raw)), args.java, initial=args.initial)
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
