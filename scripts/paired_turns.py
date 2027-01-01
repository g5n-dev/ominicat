#!/usr/bin/env python3
"""Measure and verify complete, changing WebSocket evaluation reports over loopback."""
import argparse
import json
import os
from pathlib import Path
import statistics
import subprocess
import tempfile

from paired_workload import ROOT, SERVER, CONVERSATION, HEAP, environment, interval_sources, parse_json, privacy_check, schedule, sha

PROBE = 'validation/turns/TurnRoundTrip.java'
TRANSPORT = 'ominicat-server/src/main/java/io/ominicat/server/'
PEER = 'ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'
CASES = [(256, 1), (256, 8), (10000, 1), (10000, 8), (10000, 64)]
MATRIX = {'variants': ('A', 'B')}
CLASSES = {'TurnRoundTrip.class', 'RawWebSocketClient.class', 'RawWebSocketClient$Message.class'}
SHARED = [SERVER, TRANSPORT + 'FrameCodec.java', TRANSPORT + 'OminiCatServer.java',
          *[CONVERSATION + name + '.java' for name in ('ConversationWindow', 'ConversationMetrics',
                                                       'ConversationEvaluatorProcessor', 'PolicyRules')]]
EXTRA = [CONVERSATION + name + '.java' for name in ('RollingEvaluation', 'DisjointIntervals')]
FILES = {'A': SHARED, 'B': SHARED + EXTRA, 'probe': [PROBE, PEER, 'scripts/paired_turns.py', 'scripts/paired_workload.py']}


def sources(profile):
    if profile == 'rolling':
        return FILES
    if profile == 'literal':
        return {'A': SHARED + EXTRA, 'B': SHARED + EXTRA + [CONVERSATION + 'LiteralSearch.java'],
                'probe': FILES['probe']}
    raise ValueError('unknown evaluation experiment')


def hashes(base, profile='rolling'):
    result = {}
    for label, names in sources(profile).items():
        root = base if label == 'A' else ROOT
        paths = interval_sources(names, lambda name: (root / name).is_file())
        result[label] = {name: sha(root / name) for name in paths}
    return result


def collect(base, profile):
    host = environment()
    data = dict(profile=profile, host=host, hashes=hashes(base, profile), javaArgs=HEAP, rows=[])
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac', '--release', '17', '-cp', ROOT / SERVER, '-d', tmp, ROOT / PROBE, ROOT / PEER],
                       check=True)
        compiled = Path(tmp) / 'io/ominicat/server'
        data['compiled'] = {name: sha(compiled / name) for name in sorted(CLASSES)}
        for capacity, prohibited in CASES:
            for block, side in schedule(MATRIX):
                jar = (base if side == 'A' else ROOT) / SERVER
                cp = os.pathsep.join([str(jar), tmp])
                cmd = ['java', *HEAP, '-cp', cp, 'io.ominicat.server.TurnRoundTrip', str(capacity), str(prohibited)]
                sample = parse_json('turns', subprocess.check_output(cmd, text=True, timeout=480))
                data['rows'].append(dict(side=side, block=block, **sample))
                print(capacity, prohibited, block, side, round(statistics.mean(sample['latencyNs'])), flush=True)
    if hashes(base, profile) != data['hashes']:
        raise ValueError('source or artifact changed during collection')
    return data


def summarize(data):
    if data['javaArgs'] != HEAP or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('wrong runtime')
    # The first archive predates named experiments.
    files = sources(data.get('profile', 'rolling'))
    groups = []
    for label, keys in files.items():
        observed = data['hashes'][label]
        groups.append((observed, interval_sources(keys, observed.__contains__)))
    for items, keys in [*groups, (data['compiled'], CLASSES)]:
        if set(items) != set(keys) or any(len(d) != 64 or set(d) - set('0123456789abcdef') for d in items.values()):
            raise ValueError('invalid source fingerprints')
    if data['hashes']['A'][SERVER] == data['hashes']['B'][SERVER]:
        raise ValueError('expected two artifacts')
    plan = [(n, rules, block, side) for n, rules in CASES for block, side in schedule(MATRIX)]
    for expected, row in zip(plan, data['rows'], strict=True):
        if expected != (row['capacity'], row['prohibited'], row['block'], row['side']) or row['warmup'] != 48:
            raise ValueError('incomplete or reordered run')
        times = row['latencyNs']
        if (len(times) != 160 or sorted(times) != times
                or any(type(n) is not int or n <= 0 for n in [row['allocatedBytes'], row['firstNs'], row['secondNs'], *times])):
            raise ValueError('invalid timing or allocation')
    for capacity, prohibited in CASES:
        rows = [r for r in data['rows'] if (r['capacity'], r['prohibited']) == (capacity, prohibited)]
        times = {}
        for side in 'AB':
            group = [r for r in rows if r['side'] == side]
            values = [statistics.mean(r['latencyNs']) / 1000 for r in group]
            times[side] = values
            allocated = statistics.mean(r['allocatedBytes'] / 160 for r in group)
            tails = [statistics.mean(r['latencyNs'][pos] for r in group) / 1000 for pos in (79, 158)]
            print(f'{capacity}/{prohibited} {side} {statistics.mean(values):.2f} µs [{min(values):.2f}, {max(values):.2f}] '
                  f'P50 {tails[0]:.2f} P99 {tails[1]:.2f} {allocated:.2f} B/op')
        ratios = [sum(times['A'][i:i+2]) / sum(times['B'][i:i+2]) for i in range(0, 6, 2)]
        print(f'{statistics.mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='built baseline checkout')
    parser.add_argument('--profile', choices=['rolling', 'literal'], help='source sets for a new comparison')
    args = parser.parse_args(argv)
    if args.profile and not args.base:
        parser.error('saved observations already declare their source sets')
    if args.base and args.file.exists():
        parser.error('collection needs a new file')
    if args.base:
        data = collect(args.base.resolve(), args.profile or 'rolling')
        raw = (json.dumps({k: v for k, v in data.items() if k != 'rows'}, indent=2).rstrip()[:-2]
               + ',\n  "rows": [\n' + ',\n'.join('    ' + json.dumps(r) for r in data['rows']) + '\n  ]\n}\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('turns', privacy_check('turns', raw)))
    if args.base:
        with args.file.open('xb') as output:
            output.write(raw)


if __name__ == '__main__':
    main()
