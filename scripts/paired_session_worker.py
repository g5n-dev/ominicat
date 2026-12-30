#!/usr/bin/env python3
"""Java 17 worker allocation and synchronous fan-out controls on both routing JARs."""
import argparse
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import tempfile

import paired_workload as trial
from paired_session_setup import read

SPEC = trial.WORKLOADS['routing']
COUNTS = (0, 1, 16)
DEPTHS = (1, 4, 16)
WORKER = 'SessionWorkerBytes'
BURST = 'SessionBurst'


def source(probe):
    if probe not in (WORKER, BURST):
        raise ValueError('unknown worker probe')
    return trial.ROOT / 'validation' / (probe + '.java')


def schedule(probe):
    for depth in DEPTHS if probe == BURST else (None,):
        for block, side in trial.schedule(SPEC):
            yield depth, block, side


def collect(base, probe):
    fixture = source(probe)
    hashes = trial.fingerprints(base, SPEC)
    data = dict(host=trial.environment(), hashes=hashes, runner=trial.sha(Path(__file__)),
                probe=probe, fixture=trial.sha(fixture), heap=trial.HEAP,
                warmup=6 if probe == BURST else 300, rows=[])
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac', '--release', '17', '-cp', trial.ROOT / trial.SERVER, '-d', tmp, fixture], check=True)
        data['compiled'] = {p.name: trial.sha(p) for p in sorted(Path(tmp).rglob('*.class'))}
        for depth, block, side in schedule(probe):
            server = (base if side == 'A' else trial.ROOT) / trial.SERVER
            cmd = ['java', *trial.HEAP, '-cp', os.pathsep.join([str(server), tmp]), probe]
            if depth is not None:
                cmd.append(str(depth))
            samples = subprocess.check_output(cmd, text=True, timeout=120).splitlines()
            data['rows'].append(dict(block=block, side=side,
                                     samples=[trial.parse_json('worker', sample) for sample in samples]))
    if (hashes != trial.fingerprints(base, SPEC) or data['fixture'] != trial.sha(fixture)
            or data['runner'] != trial.sha(Path(__file__))):
        raise ValueError('source or artifact changed during collection')
    return data


def check_samples(depth, samples):
    if depth is None:
        for frames, sample in zip((n for n in COUNTS for _ in range(5)), samples, strict=True):
            if (set(sample) != {'sessions', 'frames', 'bytes'} or sample['sessions'] != 100
                    or sample['frames'] != frames or (frames and not sample['bytes'])):
                raise ValueError('invalid worker sample')
    elif (len(samples) != 5 or any(set(s) != {'count', 'depth', 'elapsed', 'cpu', 'bytes'}
                                  or s['count'] != 524288 or s['depth'] != depth
                                  or not s['elapsed'] or not s['cpu'] for s in samples)):
        raise ValueError('invalid burst sample')
    if any(type(x) is not int or not 0 <= x < 2**63 for sample in samples for x in sample.values()):
        raise ValueError('invalid worker counter')


def summarize(data, paired, probe=WORKER):
    source(probe)
    classes = {probe + '.class', probe + '$Stage.class'}
    if (paired['workload'] != 'routing' or data['host'] != paired['host'] or data['hashes'] != paired['hashes']
            or data['heap'] != trial.HEAP or data['warmup'] != (6 if probe == BURST else 300)
            or data['probe'] != probe or set(data['compiled']) != classes
            or 'version "17.' not in data['host']['jvm'][0]):
        raise ValueError('worker comparison differs from routing run')
    for digest in (data['runner'], data['fixture'], *data['compiled'].values()):
        if not re.fullmatch('[0-9a-f]{64}', digest):
            raise ValueError('invalid source or artifact fingerprint')
    result = {}
    for (depth, block, side), row in zip(schedule(probe), data['rows'], strict=True):
        if (row['block'], row['side']) != (block, side):
            raise ValueError('worker trial out of order')
        samples = row['samples']
        check_samples(depth, samples)
        if probe == WORKER:
            for frames in COUNTS:
                total = sum(s['bytes'] for s in samples if s['frames'] == frames)
                result.setdefault((frames, side), []).append(total / 500)
        else:
            for metric in ('elapsed', 'cpu', 'bytes'):
                per_frame = statistics.mean(s[metric] / s['count'] for s in samples)
                result.setdefault((depth, side, metric), []).append(per_frame)
    for case, values in result.items():
        print(*case, f'{statistics.mean(values):.2f} [{min(values):.2f}, {max(values):.2f}]')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--paired', type=Path, required=True)
    parser.add_argument('--base', type=Path, help='built baseline checkout for collection')
    parser.add_argument('--burst', action='store_true', help='measure repeated emissions on a single worker')
    args = parser.parse_args()
    if args.base and args.file.exists():
        parser.error('a new file is required')
    comparison = read(args.paired)
    trial.summarize(comparison)
    selected = BURST if args.burst else WORKER
    result = collect(args.base.resolve(), selected) if args.base else read(args.file)
    summarize(result, comparison, selected)
    if args.base:
        output = json.dumps(result, indent=2, allow_nan=False) + '\n'
        trial.privacy_check('worker', output.encode())
        with args.file.open('x') as out:
            out.write(output)
