#!/usr/bin/env python3
"""Paired session construction, first output, graceful cleanup and worker join."""
import argparse
import json
import os
from pathlib import Path
import re
import statistics
import subprocess

import paired_workload as w

RUNNER = Path(__file__)
LAUNCH = dict(fixture='SessionSetupProbe', helpers=['DirectStateProbe.java'],
              variants={'A': None, 'B': None}, source=w.CORE + 'PipelineSession.java',
              shared=[w.CORE + name + '.java' for name in
                      ('Pipeline', 'SessionOptions', 'WorkerThreads', 'Frame', 'SessionQueue', 'SynchronousSink')])


def check_launch(data, mode):
    hashes = data['hashes']
    if (mode not in ('build', 'deferred') or data['launch'] != mode
            or not re.fullmatch('[0-9a-f]{40}', data['baseCommit'])
            or set(hashes) != {'variants', 'fixture', 'probe'} or set(hashes['variants']) != {'A', 'B'}
            or set(hashes['fixture']) != set(w.fixture_files(LAUNCH))):
        raise ValueError('unexpected launch inputs')
    digests = [hashes['probe'], *hashes['fixture'].values()]
    for side, variant in hashes['variants'].items():
        if set(variant['sources']) != set(w.source_files(LAUNCH, side)):
            raise ValueError('missing launch source')
        digests.extend([variant['jar'], *variant['sources'].values()])
    a, b = (hashes['variants'][side] for side in 'AB')
    if (a['jar'] == b['jar'] or any(not re.fullmatch('[0-9a-f]{64}', d) for d in digests)
            or {p for p in a['sources'] if a['sources'][p] != b['sources'][p]} != {LAUNCH['source']}):
        raise ValueError('mixed launch artifacts')


def setup_spec(paired):
    key = paired['workload']
    if key not in ('routing', 'builder'):
        raise ValueError('the comparison does not include the session setup probe')
    return w.WORKLOADS[key]


def collect(base, paired, *, mode=None, feature=17):
    spec = LAUNCH if mode else setup_spec(paired)
    hashes = w.fingerprints(base, spec)
    data = dict(host=w.environment(feature), hashes=hashes, runner=w.sha(RUNNER),
                heap=w.HEAP, warmup=2048 if mode else 300,
                includeBuild=bool(mode) or paired['workload'] == 'builder', rows=[])
    if mode:
        data.update(launch=mode, baseCommit=subprocess.check_output(
            ['git', '-C', base, 'rev-parse', 'HEAD'], text=True).strip())
    for block, side in w.schedule(spec):
        jar = (base if side == 'A' else w.ROOT) / w.SERVER
        args = ['java', *w.HEAP, '-Dominicat.serverSha256=' + hashes['variants'][side]['jar'],
                '-Dominicat.probeSha256=' + hashes['probe'], '-cp', os.pathsep.join([str(jar), str(w.JAR)]),
                'io.ominicat.benchmarks.SessionSetupProbe']
        if mode:
            args.extend([mode, 'extended'])
        elif data['includeBuild']:
            args.append('build')
        raw = subprocess.check_output(args, timeout=120, text=True)
        samples = [w.parse_json('startup', line) for line in raw.splitlines()]
        data['rows'].append(dict(block=block, side=side, samples=samples))
    if w.fingerprints(base, spec) != hashes or data['runner'] != w.sha(RUNNER):
        raise ValueError('source or artifact changed')
    return data


def summarize(data, paired, *, mode=None, feature=17):
    if mode:
        spec = LAUNCH
        check_launch(data, mode)
    else:
        spec = setup_spec(paired)
        if feature != 17 or data['hashes'] != paired['hashes'] or data['host'] != paired['host']:
            raise ValueError('mismatched session measurements')
    if (data['heap'] != w.HEAP or data['warmup'] != (2048 if mode else 300)
            or feature not in (17, 21, 25) or f'version "{feature}.' not in data['host']['jvm'][0]
            or data.get('includeBuild', False) is not (bool(mode) or paired['workload'] == 'builder')
            or not re.fullmatch('[0-9a-f]{64}', data['runner'])):
        raise ValueError('mismatched session measurements')
    group = 1024 if mode else 100
    for expected, row in zip(w.schedule(spec), data['rows'], strict=True):
        if (row['block'], row['side']) != expected or len(row['samples']) != 5:
            raise ValueError('missing group or reordered crossover')
        for sample in row['samples']:
            if (set(sample) != {'sessions', 'openNs', 'joinedNs', 'callerBytes'} or sample['sessions'] != group
                    or any(type(x) is not int or x <= 0 for x in sample.values())
                    or sample['joinedNs'] < sample['openNs']):
                raise ValueError('invalid setup counters')
    for metric in ['callerBytes', 'openNs', 'joinedNs']:
        for side in 'AB':
            values = [sum(sample[metric] for sample in row['samples']) / (group * 5)
                      for row in data['rows'] if row['side'] == side]
            print(metric, side, f'{statistics.mean(values):.2f} [{min(values):.2f}, {max(values):.2f}]')


def read(path):
    return w.parse_json('sessions', w.privacy_check('sessions', path.read_bytes()))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    kind = parser.add_mutually_exclusive_group(required=True)
    kind.add_argument('--paired', type=Path, help='matching session routing or construction JMH observations')
    kind.add_argument('--launch', choices=('build', 'deferred'), help='standalone launch comparison')
    parser.add_argument('--java', type=int, choices=(17, 21, 25), default=17)
    parser.add_argument('--base', type=Path, help='built baseline checkout for a new comparison')
    args = parser.parse_args()
    if args.base and args.file.exists():
        parser.error('a new file is required')
    comparison = read(args.paired) if args.paired else None
    if comparison is not None:
        if args.java != 17:
            parser.error('paired JMH runs require Java 17')
        w.summarize(comparison)
    options = dict(mode=args.launch, feature=args.java)
    result = collect(args.base.resolve(), comparison, **options) if args.base else read(args.file)
    summarize(result, comparison, **options)
    if args.base:
        content = json.dumps(result, indent=2, allow_nan=False) + '\n'
        w.privacy_check('sessions', content.encode())
        with args.file.open('x') as out:
            out.write(content)
