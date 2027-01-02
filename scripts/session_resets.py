#!/usr/bin/env python3
"""Compare cancellation, replacement delivery and total refill costs for full sessions."""
import argparse
import json
from pathlib import Path
import re
import statistics
import subprocess

from package_profiles import parse_json, privacy_check
from session_admission import CORE, ORDER, PROBE, ROOT, RUNTIMES, collect, matches_runtime, schedule, settings, sha

INITIAL = 'fbfa5b05087ab76dcefd14d76c42aabc631a9540'
SOURCE = 'ominicat-core/src/main/java/io/ominicat/core/'
BENCH = 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/'
ENTRY = 'io.ominicat.benchmarks.ResetBacklogProbe'
COLUMNS = ['capacity', 'warmup', 'count']
CASES = [[256, 2048, 4096], [4096, 512, 1024], [8192, 512, 1024], [8193, 512, 1024],
         [65536, 128, 512], [1000000, 128, 256]]
TIMES = ('fence', 'replacement', 'cycle')
PROBES = [BENCH + 'ResetBacklogProbe.java', BENCH + 'DirectStateProbe.java',
          'scripts/session_resets.py', 'scripts/session_admission.py']
SOURCES = [CORE, *[SOURCE + name + '.java' for name in
                   ('Frame', 'Pipeline', 'PipelineSession', 'SessionQueue', 'SessionOptions', 'WorkerThreads')]]


def fingerprints(roots):
    commit = subprocess.check_output(['git', '-C', roots['A'], 'rev-parse', 'HEAD'], text=True).strip()
    variants = {}
    for side, root in roots.items():
        # Before queue extraction the entire FIFO lived inside PipelineSession.
        sources = {path: sha(root / path) for path in SOURCES
                   if not (side == 'A' and commit == INITIAL and path == SOURCE + 'SessionQueue.java')}
        variants[side] = dict(coreJarSha256=sources.pop(CORE), sources=sources)
    return dict(baseCommit=commit, probeSha256=sha(PROBE), fixtures={p: sha(ROOT / p) for p in PROBES},
                variants=variants)


def validate(data, feature, *, initial=False):
    if (data['entry'], data['settings'], data['scenarios'], data['columns'], data['blocks'], data['forkOrder']) != (
            ENTRY, settings(feature), CASES, COLUMNS, 3, ORDER):
        raise ValueError('unexpected reset workload')
    if (not re.fullmatch('[0-9a-f]{40}', data['baseCommit']) or not data['host']['jvm']
            or not matches_runtime(data['host']['jvm'][0], feature)):
        raise ValueError('missing baseline or runtime')
    hashes = [data['probeSha256'], *data['fixtures'].values()]
    if set(data['fixtures']) != set(PROBES):
        raise ValueError('missing fixture hashes')
    a, b = (data['variants'][side] for side in 'AB')
    if initial != (data['baseCommit'] == INITIAL):
        raise ValueError('unexpected reset comparison')
    queue = SOURCE + 'SessionQueue.java'
    for side, part in zip('AB', (a, b)):
        expected = set(SOURCES[1:])
        if side == 'A' and initial:
            expected.remove(queue)
        if set(part['sources']) != expected:
            raise ValueError('missing reset sources')
        hashes.extend([part['coreJarSha256'], *part['sources'].values()])
    changed = {name for name in a['sources'] if a['sources'][name] != b['sources'][name]}
    if (initial and SOURCE + 'PipelineSession.java' not in changed) or (not initial and changed != {queue}):
        raise ValueError('unexpected kernel changes')
    if (a['coreJarSha256'] == b['coreJarSha256']
            or any(not re.fullmatch('[0-9a-f]{64}', digest) for digest in hashes)):
        raise ValueError('invalid reset fingerprints')
    for row, (block, fork, side, case) in zip(data['rows'], schedule(CASES), strict=True):
        if ((row['block'], row['fork'], row['variant']) != (block, fork, side)
                or [row[key] for key in COLUMNS] != case):
            raise ValueError('missing or reordered reset measurement')
        metrics = [time + suffix for suffix in ('Ns', 'P99Ns') for time in TIMES]
        if (set(row) != {'block', 'fork', 'variant', *COLUMNS, *metrics, 'cpuNs', 'allocatedBytes'}
                or any(type(value) is not int or not 0 < value < 2**63 for k, value in row.items() if k != 'variant')):
            raise ValueError('invalid reset counters')
        for suffix in ('Ns', 'P99Ns'):
            if not row['fence' + suffix] <= row['replacement' + suffix] <= row['cycle' + suffix]:
                raise ValueError('impossible reset ordering')
        if any(row[k + 'Ns'] > row[k + 'P99Ns'] for k in TIMES):
            raise ValueError('inconsistent reset quantiles')


def summarize(data, feature, *, initial=False):
    validate(data, feature, initial=initial)
    for capacity, _, count in CASES:
        print(capacity, 'pending')
        for key in [time + suffix for time in TIMES for suffix in ('Ns', 'P99Ns')] + ['cpuNs', 'allocatedBytes']:
            divisor = count if key in ('cpuNs', 'allocatedBytes') else 1
            a, b = ([r[key] / divisor for r in data['rows'] if r['variant'] == side and r['capacity'] == capacity]
                    for side in 'AB')
            ratios = [sum(a[i:i+2]) / sum(b[i:i+2]) for i in (0, 2, 4)]
            print(f'  {key} {statistics.mean(a):.2f} -> {statistics.mean(b):.2f} '
                  f'{statistics.mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--collect', type=Path, metavar='BASELINE')
    parser.add_argument('--java', type=int, choices=RUNTIMES, default=17)
    parser.add_argument('--initial', action='store_true', help='compare the original session before queue extraction')
    args = parser.parse_args()
    if args.collect:
        if args.file.exists():
            parser.error('refusing to overwrite existing results')
        report = collect(args.collect.resolve(), args.java, cases=CASES, entry=ENTRY,
                         columns=COLUMNS, identify=fingerprints)
        raw = (json.dumps(report, indent=2) + '\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('reset', privacy_check('reset', raw)), args.java, initial=args.initial)
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
