#!/usr/bin/env python3
"""Run deployed JARs with a shared synthetic JMH fixture or check the saved observations."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import statistics
import subprocess
import tempfile

from package_profiles import parse_json, privacy_check

ROOT = Path(__file__).resolve().parents[1]
SERVER = 'ominicat-server/target/ominicat-server.jar'
JAR = ROOT / 'ominicat-benchmarks/target/ominicat-benchmarks.jar'
FIXTURES = ROOT / 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks'
HEAP = ['-Xms512m', '-Xmx512m']
ARGS = ['-f', '1', '-wi', '3', '-i', '5', '-w', '500ms', '-r', '500ms', '-t', '1', '-foe', 'true', '-prof', 'gc']
BODY = 'ominicat-providers/src/main/java/io/ominicat/providers/'
WORKLOADS = {
    'reset': dict(fixture='TranscriptResetProbe', method='exercise', parameter='scenario',
                  scenarios=['256-0', '256-1', '10000-0', '10000-1', '10000-8', '10000-33',
                             '10000-100', '10000-101', '10000-2048', '256-256', 'commit'],
                  variants={'A': None, 'B': None}, source=BODY + 'TranscriptGateFactory.java'),
    'body': dict(fixture='BodyReadProbe', method='readBatch', scenarios=['64', '4096'], parameter='bytes',
                 variants={'A': 'legacy', 'B': 'default', 'C': 'idle'}, source=BODY + 'CompatibleClient.java',
                 extra=BODY + 'PublisherInputStream.java'),
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def schedule(spec):
    sides = list(spec['variants'])
    for block in range(3):
        start = block % len(sides)
        order = sides[start:] + sides[:start]
        for side in order + order[::-1]:
            yield block + 1, side


def fingerprints(base, spec):
    files = {name: sha(FIXTURES / name) for name in (spec['fixture'] + '.java', 'DeploymentProbe.java')}
    variants = {}
    for side, root in [('A', base), ('B', ROOT)]:
        sources = [spec['source']]
        if side == 'B' and 'extra' in spec:
            sources.append(spec['extra'])
        variants[side] = dict(jar=sha(root / SERVER), sources={path: sha(root / path) for path in sources})
    return dict(probe=sha(JAR), fixture=files, variants=variants)


def collect(base, name):
    spec = WORKLOADS[name]
    hashes = fingerprints(base, spec)
    jvm = subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True).splitlines()
    if len(jvm) != 3 or 'version "17.' not in jvm[0]:
        raise ValueError('expected Java 17')
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(cpu=cpu, processors=os.cpu_count(), os=platform.platform(), arch=platform.machine(), jvm=jvm)
    data = dict(workload=name, host=host, hashes=hashes, heap=HEAP, args=ARGS, rows=[])
    entry = 'io.ominicat.benchmarks.' + spec['fixture'] + '.' + spec['method']
    with tempfile.TemporaryDirectory() as scratch:
        path = Path(scratch) / 'jmh.json'
        for block, side in schedule(spec):
            dist = 'A' if side == 'A' else 'B'
            jar = (base if dist == 'A' else ROOT) / SERVER
            params = ['-p', spec['parameter'] + '=' + ','.join(spec['scenarios'])]
            mode = spec['variants'][side]
            if mode:
                params += ['-p', 'mode=' + mode]
            command = ['java', *HEAP, '-Dominicat.serverSha256=' + hashes['variants'][dist]['jar'],
                       '-Dominicat.probeSha256=' + hashes['probe'], '-cp', os.pathsep.join([str(jar), str(JAR)]),
                       'org.openjdk.jmh.Main', '^' + entry.replace('.', r'\.') + '$', *params,
                       *ARGS, '-rf', 'json', '-rff', str(path)]
            print('Block', block, 'variant', side, flush=True)
            path.unlink(missing_ok=True)
            subprocess.run(command, check=True, timeout=300)
            observations = parse_json('jmh', path.read_text())
            if len(observations) != len(spec['scenarios']):
                raise ValueError('missing or duplicated JMH cases')
            cases = {}
            for row in observations:
                key = row['params'][spec['parameter']]
                if (row['benchmark'] != entry or row['params'].get('mode') != mode or row['forks'] != 1
                        or (row['warmupTime'], row['measurementTime']) != ('500 ms', '500 ms')
                        or row['threads'] != 1 or row['warmupIterations'] != 3 or row['measurementIterations'] != 5
                        or row['primaryMetric']['scoreUnit'] != 'ns/op'
                        or row['secondaryMetrics']['gc.alloc.rate.norm']['scoreUnit'] != 'B/op'):
                    raise ValueError('wrong JMH configuration')
                cases[key] = dict(ns=row['primaryMetric']['rawData'][0],
                                  bytes=row['secondaryMetrics']['gc.alloc.rate.norm']['rawData'][0])
            if set(cases) != set(spec['scenarios']):
                raise ValueError('wrong parameter matrix')
            data['rows'].append(dict(block=block, variant=side, cases=cases))
    if fingerprints(base, spec) != hashes:
        raise ValueError('source or JAR changed during collection')
    return data


def summarize(data):
    spec = WORKLOADS[data['workload']]
    if data['args'] != ARGS or data['heap'] != HEAP or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('unexpected JMH settings')
    hashes = data['hashes']
    values = [hashes['probe'], *hashes['fixture'].values()]
    for side in 'AB':
        artifacts = hashes['variants'][side]
        sources = {spec['source']}
        if side == 'B' and 'extra' in spec:
            sources.add(spec['extra'])
        if set(artifacts['sources']) != sources:
            raise ValueError('missing workload source hash')
        values.extend([artifacts['jar'], *artifacts['sources'].values()])
    if (hashes['variants']['A']['jar'] == hashes['variants']['B']['jar']
            or set(hashes['fixture']) != {spec['fixture'] + '.java', 'DeploymentProbe.java'}
            or any(len(x) != 64 or set(x) - set('0123456789abcdef') for x in values)):
        raise ValueError('invalid fingerprints')
    for row, (block, side) in zip(data['rows'], schedule(spec), strict=True):
        if (row['block'], row['variant'], set(row['cases'])) != (block, side, set(spec['scenarios'])):
            raise ValueError('incomplete block, order or parameters')
        for sample in row['cases'].values():
            for key in ('ns', 'bytes'):
                measured = sample[key]
                if len(measured) != 5 or not all(type(v) in (float, int) and math.isfinite(v) and v >= 0 for v in measured):
                    raise ValueError('invalid JMH sample')
                if key == 'ns' and min(measured) <= 0:
                    raise ValueError('invalid timing')
    for case in spec['scenarios']:
        baseline = []
        for side in spec['variants']:
            observations = [r['cases'][case] for r in data['rows'] if r['variant'] == side]
            times = [statistics.mean(r['ns']) for r in observations]
            alloc = statistics.mean(statistics.mean(r['bytes']) for r in observations)
            if side == 'A':
                baseline = times
            ratios = [sum(baseline[i:i+2]) / sum(times[i:i+2]) for i in range(0, 6, 2)]
            print(f'{case} {side}: {statistics.mean(times):.2f} ns/op [{min(times):.2f}, {max(times):.2f}], '
                  f'{alloc:.3f} B/op, {statistics.mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='built baseline checkout')
    parser.add_argument('--collect', choices=WORKLOADS)
    args = parser.parse_args()
    if bool(args.collect) != bool(args.base) or (args.collect and args.file.exists()):
        parser.error('collection requires --base, --collect and an unused output path')
    raw = ((json.dumps(collect(args.base.resolve(), args.collect), indent=2, allow_nan=False) + '\n').encode()
           if args.collect else args.file.read_bytes())
    summarize(parse_json('workload', privacy_check('workload', raw)))
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
