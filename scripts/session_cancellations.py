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
SMALL = [[n, 1, -1, 16384, 32768] for n in (1, 16, 64, 256)]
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


def comparison(initial, actions):
    if actions:
        if initial:
            raise ValueError('action storage comparison needs two revisions with action tables')
        return dict.fromkeys('AB', SOURCES['B']), {SOURCE + 'CancellationActions.java'}
    return (ORIGINAL, CHANGES) if initial else (SOURCES, {SESSION})


def fingerprints(roots, *, initial=False, actions=False):
    sources, _ = comparison(initial, actions)
    return paired_fingerprints(roots, PROBES, sources)


def validate(data, feature, *, initial=False, actions=False, small=False):
    cases = SMALL if small else CASES
    verify_setup(data, feature, entry=ENTRY, columns=COLUMNS, cases=cases)
    if initial != (data['baseCommit'] == INITIAL):
        raise ValueError('unexpected cancellation baseline')
    verify_pair(data, PROBES, *comparison(initial, actions))
    metrics = {'cpuNs', 'allocatedBytes', *(key + suffix for key in TIMES for suffix in ('Ns', 'P99Ns'))}
    for row, (block, fork, side, case) in zip(data['rows'], schedule(cases), strict=True):
        capacity, stride, early, warmup, count = case
        expected_actions = 0 if stride == 0 else 1 + (capacity - 1) // stride - int(early >= 0)
        expected = dict(block=block, fork=fork, variant=side, **dict(zip(COLUMNS, case)), actions=expected_actions,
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


def summarize(data, feature, *, initial=False, actions=False, small=False):
    validate(data, feature, initial=initial, actions=actions, small=small)
    for capacity, stride, early, _, count in data['scenarios']:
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
    parser.add_argument('--small', action='store_true', help='give small batches a longer warmup and measurement')
    kind = parser.add_mutually_exclusive_group()
    kind.add_argument('--actions', action='store_true', help='compare action storage with the same session code')
    kind.add_argument('--initial', action='store_true', help='compare against the original distribution')
    args = parser.parse_args()
    options = dict(initial=args.initial, actions=args.actions)
    if args.collect:
        if args.file.exists():
            parser.error('refusing to overwrite existing results')
        report = collect(args.collect.resolve(), args.java, cases=SMALL if args.small else CASES, entry=ENTRY,
                         columns=COLUMNS, identify=partial(fingerprints, **options))
        raw = (json.dumps(report, indent=2) + '\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('cancellations', privacy_check('cancellations', raw)), args.java, small=args.small, **options)
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
