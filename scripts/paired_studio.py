#!/usr/bin/env python3
"""Use isolated headless Chromium processes to measure task-board updates with synthetic inputs."""
import argparse
import html
import json
import math
import os
from pathlib import Path
import platform
import re
import shutil
import statistics
import subprocess
import tempfile

from paired_workload import ROOT, parse_json, privacy_check, schedule, sha

WEB = 'ominicat-server/src/main/resources/web/'
DRIVER = 'validation/studio/board.js'
PAGE = [WEB + name for name in ('index.html', 'console.css', 'console.js')]
SIDES = ('A', 'B', 'C')
FILES = dict(A=PAGE, B=PAGE, C=PAGE, probe=[DRIVER, 'scripts/paired_studio.py', 'scripts/paired_workload.py'])
KINDS = ('idle', 'metadata', 'frame', 'append')
STAGES = (4, 24)
FLAGS = ['--headless', '--disable-background-networking', '--disable-extensions', '--disable-sync',
         '--disable-component-update', '--no-first-run', '--no-default-browser-check',
         '--window-size=1440,900', '--disable-gpu', '--dump-dom']
SETTINGS = dict(flags=FLAGS, warmup=16, samples=5, operations=dict(idle=200, metadata=12, frame=12, append=12))


def plan():
    return [(n, block, side) for n in STAGES for block, side in schedule({'variants': SIDES})]


def source(base, side, name):
    # B uses the candidate JS with baseline CSS to isolate the selector change.
    return (base if side == 'A' or (side == 'B' and name == PAGE[1]) else ROOT) / name


def hashes(base):
    return {side: {name: sha(source(base, side, name)) for name in files}
            for side, files in FILES.items()}


def run(browser, base, side, stages):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for name in PAGE[1:] + [DRIVER]:
            shutil.copyfile(ROOT / DRIVER if name == DRIVER else source(base, side, name), root / Path(name).name)
        index = source(base, side, PAGE[0]).read_text()
        index = index.replace('href="/console.css"', 'href="console.css"')
        index = index.replace('<script src="/console.js"', '<script src="board.js"></script><script src="console.js"')
        file = root / 'index.html'
        file.write_text(index)
        cmd = [browser, *FLAGS, '--user-data-dir=' + str(root / 'profile'), file.as_uri() + '?stages=' + str(stages)]
        page = subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL, timeout=480)
        result = re.search(r'<pre id="result">([^<]*)</pre>', page)
        if not result:
            raise ValueError('missing browser result')
        row = parse_json('studio', html.unescape(result[1]))
        if 'error' in row:
            raise ValueError(row['error'])
        return row


def collect(base, browser):
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(os=platform.platform(), cpu=cpu, processors=os.cpu_count(), arch=platform.machine(),
                browser=subprocess.check_output([browser, '--version'], text=True).strip())
    data = dict(host=host, hashes=hashes(base), settings=SETTINGS, rows=[])
    for n, block, side in plan():
        results = run(browser, base, side, n)
        data['rows'].append(dict(stages=n, block=block, side=side, results=results))
        print(n, block, side, [round(statistics.mean(results[k]['ms']), 3) for k in KINDS], flush=True)
    if data['hashes'] != hashes(base):
        raise ValueError('source changed during collection')
    return data


def summarize(data):
    if data['settings'] != SETTINGS or not data['host']['browser']:
        raise ValueError('unsupported benchmark settings')
    for label, paths in FILES.items():
        group = data['hashes'][label]
        if set(group) != set(paths) or not all(re.fullmatch('[a-f0-9]{64}', digest) for digest in group.values()):
            raise ValueError('missing or invalid source fingerprints')
    a, b, c = [data['hashes'][side] for side in SIDES]
    index, css, js = PAGE
    if (a[index] != b[index] or a[index] != c[index] or a[css] != b[css]
            or b[js] != c[js] or a[css] == c[css] or a[js] == c[js]):
        raise ValueError('expected identical HTML, shared baseline CSS and shared candidate JavaScript')
    for expected, row in zip(plan(), data['rows'], strict=True):
        if (row['stages'], row['block'], row['side']) != expected or set(row['results']) != set(KINDS):
            raise ValueError('missing or reordered browser run')
        for kind, sample in row['results'].items():
            if len(sample['ms']) != SETTINGS['samples'] or not all(
                    type(n) in (int, float) and math.isfinite(n) and n > 0 for n in sample['ms']):
                raise ValueError('invalid or incomplete timings')
            if type(sample['inserted']) is not int or sample['inserted'] < 0:
                raise ValueError('invalid element count')
            candidate = row['side'] in ('B', 'C')
            retained = kind != 'append' and candidate
            if (sample['sameCard'] is not candidate or sample['returnedFocus'] is not candidate
                    or sample['sameDetail'] is not candidate
                    or (sample['inserted'] == 0) != retained):
                raise ValueError('unexpected card replacement or missing DOM update')
    for n in STAGES:
        for kind in KINDS:
            sides = [[row['results'][kind] for row in data['rows']
                      if row['stages'] == n and row['side'] == side] for side in SIDES]
            a, b, c = [[statistics.mean(result['ms']) / SETTINGS['operations'][kind] for result in rows]
                       for rows in sides]
            ratios = [sum(a[i:i+2]) / sum(c[i:i+2]) for i in range(0, 6, 2)]
            insertions = [statistics.mean(result['inserted'] for result in rows) for rows in sides]
            print(n, kind, f'{statistics.mean(a):.4f} → {statistics.mean(b):.4f} → {statistics.mean(c):.4f} ms',
                  f'{statistics.mean(ratios):.2f}× [{min(ratios):.2f}, {max(ratios):.2f}]', insertions)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='unaltered baseline checkout')
    parser.add_argument('--browser', type=Path, help='Chrome or Chromium executable')
    args = parser.parse_args()
    if bool(args.base) != bool(args.browser) or (args.base and args.file.exists()):
        parser.error('collect with both --base and --browser and a new file, or verify an existing file')
    if args.base:
        output = collect(args.base.resolve(), args.browser.resolve())
        summarize(output)
        encoded = json.dumps(output, ensure_ascii=False, indent=2, allow_nan=False) + '\n'
        privacy_check('studio', encoded.encode())
        args.file.parent.mkdir(exist_ok=True, parents=True)
        with args.file.open('x') as file:
            file.write(encoded)
    else:
        summarize(parse_json('studio', privacy_check('studio', args.file.read_bytes())))
