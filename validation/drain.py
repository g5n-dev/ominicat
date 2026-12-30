#!/usr/bin/env python3
"""Loopback comparison of an accepted END with no timeout, the default, and a finite drain."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import statistics
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PROBE = 'validation/drain/GracefulDrain.java'
PEER = 'ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'
SERVER = 'ominicat-server/target/ominicat-server.jar'
SOURCES = ['ominicat-server/src/main/java/io/ominicat/server/' + name + '.java'
           for name in ('RuntimeConfig', 'RuntimeSnapshot', 'OminiCatServer')]
ORDER = 'ABCCBABCAACBCABBAC'
JAVA_ARGS = ['-Xms256m', '-Xmx256m', '-XX:MaxDirectMemorySize=128m']
CONFIG = 'host: 127.0.0.1\nport: 0\nmaxSessions: 1\nstages:\n  - type: drain-probe\n'
WARMUP = 96
SAMPLES = 256


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def hashes(base):
    return {k: {name: sha(root / name) for name in names}
            for k, root, names in [('A', base, [SERVER, *SOURCES]), ('B', ROOT, [SERVER, *SOURCES]),
                                   ('fixture', ROOT, [PROBE, PEER, 'validation/drain.py'])]}


def collect(base):
    jvm = subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True).splitlines()
    if 'version "17.' not in jvm[0]:
        raise ValueError('requires Java 17')
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(cpu=cpu, processors=os.cpu_count(), os=platform.platform(), arch=platform.machine(), jvm=jvm)
    data = dict(host=host, hashes=hashes(base), javaArgs=JAVA_ARGS, rows=[])
    with tempfile.TemporaryDirectory() as tmp:
        classes = Path(tmp)
        subprocess.run(['javac', '--release', '17', '-cp', ROOT / SERVER, '-d', classes, ROOT / PROBE, ROOT / PEER],
                       check=True)
        config = classes / 'server.yaml'
        for side in ORDER:
            config.write_text(CONFIG + ('drainTimeoutSeconds: 5\n' if side == 'C' else ''))
            jar = (base if side == 'A' else ROOT) / SERVER
            cp = os.pathsep.join(map(str, (jar, classes)))
            output = subprocess.check_output(['java', *JAVA_ARGS, '-cp', cp, 'io.ominicat.server.GracefulDrain',
                                              config, str(WARMUP), str(SAMPLES)], text=True, timeout=90)
            sample = json.loads(output)
            data['rows'].append(dict(side=side, **sample))
            print(side, sample, flush=True)
    if hashes(base) != data['hashes']:
        raise ValueError('source or artifact changed during collection')
    return data


def summarize(data):
    if data['javaArgs'] != JAVA_ARGS or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('wrong runtime')
    for label, keys in [('fixture', [PROBE, PEER, 'validation/drain.py']), ('A', [SERVER, *SOURCES]),
                        ('B', [SERVER, *SOURCES])]:
        items = data['hashes'][label]
        if set(items) != set(keys) or any(len(d) != 64 or set(d) - set('0123456789abcdef') for d in items.values()):
            raise ValueError('invalid source fingerprints')
    if data['hashes']['A'][SERVER] == data['hashes']['B'][SERVER]:
        raise ValueError('expected two artifacts')
    rows = data['rows']
    for side, row in zip(ORDER, rows, strict=True):
        if (row['side'], row['warmup'], row['samples']) != (side, WARMUP, SAMPLES):
            raise ValueError('incomplete or reordered run')
        if any(type(row[k]) is not int or row[k] <= 0 for k in ('elapsedNs', 'allocatedBytes', 'cpuNs', 'endP50Ns', 'endP99Ns')):
            raise ValueError('invalid observation')
        if not row['endP50Ns'] <= row['endP99Ns'] <= row['elapsedNs']:
            raise ValueError('invalid latency')
    for side in 'ABC':
        print(side)
        for name in ('elapsedNs', 'allocatedBytes', 'cpuNs', 'endP50Ns', 'endP99Ns'):
            scale = 1 if name.startswith('end') else SAMPLES
            values = [row[name] / scale for row in rows if row['side'] == side]
            print(f'{name}: {statistics.mean(values):.1f} [{min(values):.1f}, {max(values):.1f}]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='build a new report against this built checkout')
    args = parser.parse_args()
    if args.base and args.file.exists():
        parser.error('collection needs a new file')
    result = collect(args.base.resolve()) if args.base else json.loads(args.file.read_text())
    summarize(result)
    if args.base:
        with args.file.open('x') as output:
            json.dump(result, output, indent=2, allow_nan=False)
            output.write('\n')
