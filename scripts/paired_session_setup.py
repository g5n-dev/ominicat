#!/usr/bin/env python3
"""Paired session construction, first output, graceful cleanup and worker join on Java 17."""
import argparse
import json
import os
from pathlib import Path
import statistics
import subprocess

import paired_workload as w

RUNNER = Path(__file__)


def setup_spec(paired):
    key = paired['workload']
    if key not in ('routing', 'builder'):
        raise ValueError('the comparison does not include the session setup probe')
    return w.WORKLOADS[key]


def collect(base, paired):
    spec = setup_spec(paired)
    hashes = w.fingerprints(base, spec)
    data = dict(host=w.environment(), hashes=hashes, runner=w.sha(RUNNER),
                heap=w.HEAP, warmup=300, includeBuild=paired['workload'] == 'builder', rows=[])
    for block, side in w.schedule(spec):
        jar = (base if side == 'A' else w.ROOT) / w.SERVER
        args = ['java', *w.HEAP, '-Dominicat.serverSha256=' + hashes['variants'][side]['jar'],
                '-Dominicat.probeSha256=' + hashes['probe'], '-cp', os.pathsep.join([str(jar), str(w.JAR)]),
                'io.ominicat.benchmarks.SessionSetupProbe']
        if data['includeBuild']:
            args.append('build')
        raw = subprocess.check_output(args, timeout=120, text=True)
        samples = [w.parse_json('startup', line) for line in raw.splitlines()]
        data['rows'].append(dict(block=block, side=side, samples=samples))
    if w.fingerprints(base, spec) != hashes or data['runner'] != w.sha(RUNNER):
        raise ValueError('source or artifact changed')
    return data


def summarize(data, paired):
    spec = setup_spec(paired)
    if (data['heap'] != w.HEAP or data['warmup'] != 300 or 'version "17.' not in data['host']['jvm'][0]
            or data.get('includeBuild', False) is not (paired['workload'] == 'builder')
            or data['hashes'] != paired['hashes']
            or data['host'] != paired['host'] or len(data['runner']) != 64
            or set(data['runner']) - set('0123456789abcdef')):
        raise ValueError('mismatched session measurements')
    for expected, row in zip(w.schedule(spec), data['rows'], strict=True):
        if (row['block'], row['side']) != expected or len(row['samples']) != 5:
            raise ValueError('missing group or reordered crossover')
        for sample in row['samples']:
            if (set(sample) != {'sessions', 'openNs', 'joinedNs', 'callerBytes'} or sample['sessions'] != 100
                    or any(type(x) is not int or x <= 0 for x in sample.values())
                    or sample['joinedNs'] < sample['openNs']):
                raise ValueError('invalid setup counters')
    for metric in ['callerBytes', 'openNs', 'joinedNs']:
        for side in 'AB':
            values = [sum(sample[metric] for sample in row['samples']) / 500
                      for row in data['rows'] if row['side'] == side]
            print(metric, side, f'{statistics.mean(values):.2f} [{min(values):.2f}, {max(values):.2f}]')


def read(path):
    return w.parse_json('sessions', w.privacy_check('sessions', path.read_bytes()))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--paired', type=Path, required=True, help='matching session routing or pipeline construction JMH observations')
    parser.add_argument('--base', type=Path, help='built baseline checkout for a new comparison')
    args = parser.parse_args()
    if args.base and args.file.exists():
        parser.error('a new file is required')
    comparison = read(args.paired)
    w.summarize(comparison)
    result = collect(args.base.resolve(), comparison) if args.base else read(args.file)
    summarize(result, comparison)
    if args.base:
        content = json.dumps(result, indent=2, allow_nan=False) + '\n'
        w.privacy_check('sessions', content.encode())
        with args.file.open('x') as out:
            out.write(content)
