#!/usr/bin/env python3
"""Measure complete session lifetimes and check the retained queue slots after each outcome."""
import argparse
import json
from pathlib import Path
import re
import statistics
import subprocess

from package_profiles import parse_json, privacy_check
from session_admission import CORE, ORDER, PROBE, ROOT, RUNTIMES, collect, matches_runtime, schedule, settings, sha

SOURCE = 'ominicat-core/src/main/java/io/ominicat/core/'
BENCH = 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/'
ENTRY = 'io.ominicat.benchmarks.SessionStorageProbe'
COLUMNS = ['stop', 'capacity', 'warmup', 'count']
CASES = [['DRAIN', 16, 512, 1024], ['DRAIN', 256, 512, 1024], ['DRAIN', 8192, 128, 512],
         ['DRAIN', 65536, 64, 256], ['DRAIN', 1000000, 8, 48],
         ['CLOSE', 8192, 128, 512], ['FAIL', 8192, 128, 512], ['CLOSE', 65536, 64, 256]]
PROBES = [BENCH + 'SessionStorageProbe.java', BENCH + 'DirectStateProbe.java',
          'scripts/session_storage.py', 'scripts/session_admission.py']
SOURCES = [SOURCE + name + '.java' for name in ('Frame', 'Pipeline', 'PipelineSession', 'SessionQueue',
                                                 'SessionOptions', 'WorkerThreads', 'AsyncEmitter')]


def fingerprints(roots):
    commit = subprocess.check_output(['git', '-C', roots['A'], 'rev-parse', 'HEAD'], text=True).strip()
    return dict(baseCommit=commit, probeSha256=sha(PROBE), fixtures={p: sha(ROOT / p) for p in PROBES},
                variants={side: dict(coreJarSha256=sha(root / CORE), sources={p: sha(root / p) for p in SOURCES})
                          for side, root in roots.items()})


def validate(data, feature):
    if (data['entry'], data['settings'], data['scenarios'], data['columns'], data['blocks'], data['forkOrder']) != (
            ENTRY, settings(feature), CASES, COLUMNS, 3, ORDER):
        raise ValueError('unexpected lifetime workload')
    if (not re.fullmatch('[0-9a-f]{40}', data['baseCommit']) or not data['host']['jvm']
            or not matches_runtime(data['host']['jvm'][0], feature)):
        raise ValueError('missing baseline or runtime')
    if set(data['fixtures']) != set(PROBES) or set(data['variants']) != {'A', 'B'}:
        raise ValueError('missing sources')
    hashes = [data['probeSha256'], *data['fixtures'].values()]
    a, b = (data['variants'][side] for side in 'AB')
    for part in (a, b):
        if set(part['sources']) != set(SOURCES):
            raise ValueError('missing runtime files')
        hashes.extend([part['coreJarSha256'], *part['sources'].values()])
    changes = {p for p in SOURCES if a['sources'][p] != b['sources'][p]}
    if (changes != {SOURCE + 'PipelineSession.java', SOURCE + 'SessionQueue.java'}
            or a['coreJarSha256'] == b['coreJarSha256']
            or any(not re.fullmatch('[0-9a-f]{64}', digest) for digest in hashes)):
        raise ValueError('unexpected lifetime comparison')
    for row, (block, fork, side, case) in zip(data['rows'], schedule(CASES), strict=True):
        if ((row['block'], row['fork'], row['variant']) != (block, fork, side)
                or [row[key] for key in COLUMNS] != case):
            raise ValueError('missing or reordered lifetime')
        metrics = {'cycleNs', 'cycleP99Ns', 'cpuNs', 'allocatedBytes'}
        if (set(row) != {'block', 'fork', 'variant', *COLUMNS, 'frameSlots', 'stageSlots', 'operations', *metrics}
                or any(type(row[k]) is not int or not 0 < row[k] < 2**63 for k in metrics)
                or row['cycleNs'] > row['cycleP99Ns']):
            raise ValueError('invalid lifetime counters')
        # The earlier reset change already drops large arrays on cancellation and failure.
        stop, capacity = case[:2]
        retained = capacity if side == 'A' and (stop == 'DRAIN' or capacity <= 8192) else 0
        if (row['operations'] is not (side == 'A')
                or any(type(row[k]) is not int or row[k] != retained for k in ('frameSlots', 'stageSlots'))):
            raise ValueError('unexpected storage after completion')


def summarize(data, feature):
    validate(data, feature)
    for stop, capacity, _, count in CASES:
        print(stop, capacity)
        for key in ('frameSlots', 'stageSlots', 'cycleNs', 'cycleP99Ns', 'cpuNs', 'allocatedBytes'):
            divisor = count if key in ('cpuNs', 'allocatedBytes') else 1
            a, b = ([r[key] / divisor for r in data['rows'] if r['variant'] == side
                     and (r['stop'], r['capacity']) == (stop, capacity)] for side in 'AB')
            print(f'  {key} {statistics.mean(a):.2f} -> {statistics.mean(b):.2f}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--collect', type=Path, metavar='BASELINE')
    parser.add_argument('--java', type=int, choices=RUNTIMES, default=17)
    args = parser.parse_args()
    if args.collect:
        if args.file.exists():
            parser.error('refusing to overwrite existing results')
        report = collect(args.collect.resolve(), args.java, cases=CASES, entry=ENTRY,
                         columns=COLUMNS, identify=fingerprints)
        raw = (json.dumps(report, indent=2) + '\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('storage', privacy_check('storage', raw)), args.java)
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
