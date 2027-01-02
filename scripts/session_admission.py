#!/usr/bin/env python3
"""Compare two built kernel JARs with one session admission probe, or summarize saved pairs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import statistics
import subprocess

from package_profiles import privacy_check, parse_json

ROOT = Path(__file__).resolve().parents[1]
CORE = 'ominicat-core/target/ominicat-core-0.1.0-SNAPSHOT.jar'
SESSION = 'ominicat-core/src/main/java/io/ominicat/core/PipelineSession.java'
PROBE = ROOT / 'ominicat-benchmarks/target/ominicat-benchmarks.jar'
SOURCE = ROOT / 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks/SessionAdmissionProbe.java'
ENTRY = 'io.ominicat.benchmarks.SessionAdmissionProbe'
SETTINGS = ['-Xms512m', '-Xmx512m']
RUNTIMES = (17, 21, 25)
SCENARIOS = [[1, 1, 20000, 60000], [1, 64, 100000, 500000], [16, 64, 16000, 32000],
             [16, 1, 1024, 2048], [128, 1, 64, 128], [384, 1, 32, 64]]
# Repeat the heaviest one-slot cases after a longer startup at each level of contention.
SUSTAINED = [[128, 1, 256, 512], [384, 1, 256, 512]]
HANDOFF = [[16, 1, 4096, 8192], *SUSTAINED]
COLUMNS = ['writers', 'capacity', 'warmupPerWriter', 'measuredPerWriter']
ORDER = 'ABBA per scenario, reverse scenario order in block 2'


def schedule(cases=SCENARIOS):
    for block in range(1, 4):
        for scenario in (cases[::-1] if block == 2 else cases):
            for fork, side in enumerate('ABBA', 1):
                yield block, fork, side, scenario


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprints(roots):
    commit = subprocess.check_output(['git', '-C', roots['A'], 'rev-parse', 'HEAD'], text=True).strip()
    return dict(baseCommit=commit, probeSha256=sha(PROBE), fixtureSourceSha256=sha(SOURCE),
                variants={side: {'PipelineSession.java': sha(root / SESSION), 'coreJarSha256': sha(root / CORE)}
                          for side, root in roots.items()})


def settings(feature):
    if feature not in RUNTIMES:
        raise ValueError('unsupported measurement runtime')
    return SETTINGS if feature == 17 else [*SETTINGS, f'-Dominicat.admission.java={feature}']


def matches_runtime(banner, feature):
    return re.match(rf'(?:openjdk|java) version "{feature}[."]', banner)


def collect(base, feature=17, *, cases=SCENARIOS, entry=ENTRY, columns=COLUMNS, identify=fingerprints):
    roots = {'A': base, 'B': ROOT}
    hashes = identify(roots)
    jvm = subprocess.check_output(['java', '-version'], text=True, stderr=subprocess.STDOUT).strip().splitlines()
    if len(jvm) != 3 or not matches_runtime(jvm[0], feature):
        raise ValueError(f'expected a clean Java {feature} version banner')
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(cpu=cpu, processors=os.cpu_count(), os=platform.platform(), arch=platform.machine(), jvm=jvm)
    report = dict(**hashes, host=host, settings=settings(feature), entry=entry, columns=columns,
                  scenarios=cases, blocks=3, forkOrder=ORDER, rows=[])
    for block, fork, side, scenario in schedule(cases):
        core = hashes['variants'][side]['coreJarSha256']
        probe = hashes['probeSha256']
        command = ['java', *report['settings'], '-Dominicat.directState.coreSha256=' + core,
                   '-Dominicat.directState.probeSha256=' + probe, '-cp',
                   os.pathsep.join((str(roots[side] / CORE), str(PROBE))), entry, *map(str, scenario)]
        print('Block', block, 'fork', fork, side, scenario, flush=True)
        lines = subprocess.check_output(command, text=True, timeout=270).splitlines()
        if len(lines) != 3 or lines[:2] != ['DIRECT_STATE_CORE_SHA256=' + core, 'DIRECT_STATE_PROBE_SHA256=' + probe]:
            raise ValueError('missing or mismatched probe origins')
        report['rows'].append(dict(block=block, fork=fork, variant=side, **parse_json('sample', lines[2])))
    if identify(roots) != hashes:
        raise ValueError('sources or JARs changed during collection')
    return report


def verify_setup(data, feature, *, entry, columns, cases):
    if (data['entry'], data['settings'], data['scenarios'], data['columns'], data['blocks'], data['forkOrder']) != (
            entry, settings(feature), cases, columns, 3, ORDER):
        raise ValueError('unexpected workload')
    if (not re.fullmatch('[0-9a-f]{40}', data['baseCommit']) or not data['host']['jvm']
            or not matches_runtime(data['host']['jvm'][0], feature)):
        raise ValueError('missing baseline or runtime')


def paired_fingerprints(roots, probes, sources):
    """Record a complete input set per side, including files introduced by the change."""
    commit = subprocess.check_output(['git', '-C', roots['A'], 'rev-parse', 'HEAD'], text=True).strip()
    return dict(baseCommit=commit, probeSha256=sha(PROBE), fixtures={p: sha(ROOT / p) for p in probes},
                variants={side: dict(coreJarSha256=sha(root / CORE),
                                     sources={p: sha(root / p) for p in sources[side]})
                          for side, root in roots.items()})


def verify_pair(data, probes, sources, changed):
    if set(data['fixtures']) != set(probes) or set(data['variants']) != {'A', 'B'}:
        raise ValueError('missing sources')
    hashes = [data['probeSha256'], *data['fixtures'].values()]
    for side, part in data['variants'].items():
        if set(part['sources']) != set(sources[side]):
            raise ValueError('missing runtime files')
        hashes.extend([part['coreJarSha256'], *part['sources'].values()])
    a, b = (data['variants'][side] for side in 'AB')
    shared = set(sources['A']).intersection(sources['B'])
    if ({p for p in shared if a['sources'][p] != b['sources'][p]} != changed
            or a['coreJarSha256'] == b['coreJarSha256']
            or any(not re.fullmatch('[0-9a-f]{64}', digest) for digest in hashes)):
        raise ValueError('unexpected kernel comparison')


def summarize(data, feature=17, *, cases=SCENARIOS):
    verify_setup(data, feature, entry=ENTRY, columns=COLUMNS, cases=cases)
    hashes = [data['probeSha256'], data['fixtureSourceSha256']]
    for side in 'AB':
        for key in ('PipelineSession.java', 'coreJarSha256'):
            hashes.append(data['variants'][side][key])
    if any(not re.fullmatch('[0-9a-f]{64}', value) for value in hashes):
        raise ValueError('invalid source or JAR fingerprint')
    if any(data['variants']['A'][k] == data['variants']['B'][k] for k in ('PipelineSession.java', 'coreJarSha256')):
        raise ValueError('expected distinct kernel revisions')
    groups = {}
    if len(data['rows']) != len(cases) * 3 * 4:
        raise ValueError(f'expected all {len(cases) * 3 * 4} forks')
    for row, (block, fork, side, scenario) in zip(data['rows'], schedule(cases), strict=True):
        writers, capacity, warmup, count = scenario
        if (row['block'], row['fork'], row['variant'], row['writers'], row['capacity'], row['warmup'], row['frames']) != (
                block, fork, side, writers, capacity, writers * warmup, writers * count):
            raise ValueError('incomplete or reordered block')
        if (any(type(row[k]) is not int or row[k] <= 0 for k in ('elapsedNs', 'processCpuNs', 'allocatedBytes',
                                                                  'p50Ns', 'p99Ns')) or row['p50Ns'] > row['p99Ns']):
            raise ValueError('invalid measurement')
        groups.setdefault((writers, capacity), []).append(row)
    for case, rows in groups.items():
        mean = statistics.mean
        def values(key, side):
            return [row[key] / (1 if key in ('p50Ns', 'p99Ns') else row['frames'])
                    for row in rows if row['variant'] == side]
        a, b = (values('elapsedNs', side) for side in 'AB')
        ratios = [sum(a[i:i+2]) / sum(b[i:i+2]) for i in range(0, len(a), 2)]
        print(f'{case}: speedup {mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')
        for key in ('elapsedNs', 'processCpuNs', 'allocatedBytes', 'p50Ns', 'p99Ns'):
            print(f'  {key} per frame  {mean(values(key, "A")):.2f} -> {mean(values(key, "B")):.2f}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--collect', type=Path, metavar='BASELINE', help='run fresh forks with a built baseline checkout')
    profile = parser.add_mutually_exclusive_group()
    profile.add_argument('--handoff', action='store_true',
                         help='run longer one-slot cases with 16, 128 and 384 writers')
    profile.add_argument('--sustained', action='store_true',
                         help='repeat the two most contended one-slot cases with more frames per writer')
    parser.add_argument('--java', type=int, choices=RUNTIMES, default=17,
                        help='require this Java version for collection or replay (default 17)')
    args = parser.parse_args()
    cases = HANDOFF if args.handoff else SUSTAINED if args.sustained else SCENARIOS
    if args.collect and args.file.exists():
        parser.error('refusing to overwrite existing results')
    content = ((json.dumps(collect(args.collect.resolve(), args.java, cases=cases), indent=2) + '\n').encode()
               if args.collect else args.file.read_bytes())
    summarize(parse_json('admission', privacy_check('admission', content)), args.java, cases=cases)
    if args.collect:
        with args.file.open('xb') as destination:
            destination.write(content)
