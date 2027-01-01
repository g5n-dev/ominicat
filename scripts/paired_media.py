#!/usr/bin/env python3
"""Compare Studio media operations in isolated headless Chromium processes."""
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

from paired_studio import FLAGS, PAGE, ROOT
from paired_workload import parse_json, privacy_check, schedule, sha

DRIVER = 'validation/studio/media.js'
PROBE = [DRIVER, 'scripts/paired_media.py', 'scripts/paired_studio.py', 'scripts/paired_workload.py']
SETTINGS = dict(flags=FLAGS, warmup=3, samples=7, cases={
    'encode-640': dict(bytes=640, operations=4096),
    'encode-480000': dict(bytes=480000, operations=32),
    'encode-600000': dict(bytes=600000, operations=32),
    'file-65536': dict(bytes=65536, operations=20),
    'file-600000': dict(bytes=600000, operations=6),
})


def plan():
    return list(schedule({'variants': 'AB'}))


def hashes(base):
    return {side: {name: sha(root / name) for name in files}
            for side, root, files in [('A', base, PAGE), ('B', ROOT, PAGE), ('probe', ROOT, PROBE)]}


def run(browser, source):
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        index, css, script = PAGE
        shutil.copyfile(source / css, root / 'console.css')
        # Expose the existing function only in the private measurement copy.
        marker = '  function base64(data) {'
        code = (source / script).read_text()
        if code.count(marker) != 1:
            raise ValueError('unknown Studio encoder')
        (root / 'console.js').write_text(code.replace(marker, '  window.mediaEncode = base64;\n' + marker))
        (root / 'media.js').write_text('window.mediaSettings = ' + json.dumps(SETTINGS) + ';\n'
                                       + (ROOT / DRIVER).read_text())
        page = (source / index).read_text().replace('href="/console.css"', 'href="console.css"')
        page = page.replace('<script src="/console.js"', '<script src="media.js"></script><script src="console.js"')
        file = root / 'index.html'
        file.write_text(page)
        cmd = [browser, *FLAGS, '--user-data-dir=' + str(root / 'profile'), file.as_uri() + '#debug']
        dom = subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL, timeout=180)
        result = re.search(r'<pre id="result">([^<]*)</pre>', dom)
        if not result:
            raise ValueError('no media measurement')
        value = parse_json('media', html.unescape(result[1]))
        if 'error' in value:
            raise ValueError(value['error'])
        return value


def collect(base, browser):
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(os=platform.platform(), cpu=cpu, processors=os.cpu_count(), arch=platform.machine(),
                browser=subprocess.check_output([browser, '--version'], text=True).strip(), executable=sha(browser))
    data = dict(host=host, hashes=hashes(base), settings=SETTINGS, rows=[])
    for block, side in plan():
        row = run(browser, base if side == 'A' else ROOT)
        data['rows'].append(dict(block=block, side=side, **row))
        print(block, side, [round(statistics.mean(v['ms']), 3) for v in row['results'].values()], flush=True)
    if hashes(base) != data['hashes'] or sha(browser) != host['executable']:
        raise ValueError('media sources or browser changed during collection')
    return data


def summarize(data):
    host, sources = data['host'], data['hashes']
    if data['settings'] != SETTINGS or not host['browser'] or not re.fullmatch('[a-f0-9]{64}', host['executable']):
        raise ValueError('unsupported media measurement settings')
    for side, names in [('A', PAGE), ('B', PAGE), ('probe', PROBE)]:
        if set(sources[side]) != set(names) or not all(
                re.fullmatch('[a-f0-9]{64}', digest) for digest in sources[side].values()):
            raise ValueError('invalid source hashes')
    if [k for k in PAGE if sources['A'][k] != sources['B'][k]] != [PAGE[2]]:
        raise ValueError('expected a change to JavaScript alone')
    for expected, row in zip(plan(), data['rows'], strict=True):
        if expected != (row['block'], row['side']) or set(row['results']) != set(SETTINGS['cases']):
            raise ValueError('unpaired media runs')
        if row['native'] is not True:
            raise ValueError('requires native Uint8Array Base64 support')
        for name, result in row['results'].items():
            spec = SETTINGS['cases'][name]
            if (any(result[k] != v for k, v in spec.items())
                    or result['checked'] != spec['operations'] * (SETTINGS['samples'] + SETTINGS['warmup'])
                    or len(result['ms']) != SETTINGS['samples']
                    or not all(type(n) in (int, float) and math.isfinite(n) and n > 0 for n in result['ms'])):
                raise ValueError('invalid timed batch')
    summary = {}
    for name, spec in SETTINGS['cases'].items():
        a, b = [[1000 * statistics.mean(r['results'][name]['ms']) / spec['operations']
                 for r in data['rows'] if r['side'] == side] for side in 'AB']
        ratios = [sum(a[i:i+2]) / sum(b[i:i+2]) for i in range(0, 6, 2)]
        summary[name] = a, b, ratios
        print(name, *(f'{statistics.mean(v):.3f} [{min(v):.3f}, {max(v):.3f}]' for v in summary[name]))
    return summary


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
        encoded = json.dumps(output, ensure_ascii=False, allow_nan=False) + '\n'
        privacy_check('media', encoded.encode())
        args.file.parent.mkdir(exist_ok=True, parents=True)
        with args.file.open('x') as file:
            file.write(encoded)
    else:
        summarize(parse_json('media', privacy_check('media', args.file.read_bytes())))
