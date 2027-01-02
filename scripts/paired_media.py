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
PROBE = ['scripts/paired_media.py', 'scripts/paired_studio.py', 'scripts/paired_workload.py']
SETTINGS = dict(flags=FLAGS, warmup=3, samples=7, cases={
    'encode-640': dict(bytes=640, operations=4096),
    'encode-480000': dict(bytes=480000, operations=32),
    'encode-600000': dict(bytes=600000, operations=32),
    'file-65536': dict(bytes=65536, operations=20),
    'file-600000': dict(bytes=600000, operations=6),
})


CAPTURE = dict(flags=FLAGS, warmup=6, samples=15, cases={
    'short': dict(rate=48000, seconds=2),
    '44k': dict(rate=44100, seconds=14),
    '48k': dict(rate=48000, seconds=14),
    '96k': dict(rate=96000, seconds=14),
})


DECODING = dict(flags=FLAGS, warmup=3, samples=7, cases={
    'mono-20ms': dict(channels=1, samples=480, packets=1, operations=4096, fallback=False),
    'mono-5s': dict(channels=1, samples=120000, packets=1, operations=24, fallback=False),
    'stereo-5s': dict(channels=2, samples=120000, packets=1, operations=12, fallback=False),
    'burst-5s': dict(channels=1, samples=480, packets=250, operations=12, fallback=False),
    'legacy-20ms': dict(channels=1, samples=480, packets=1, operations=4096, fallback=True),
    'legacy-burst': dict(channels=1, samples=480, packets=250, operations=12, fallback=True),
})


def profile(name):
    if name == 'encoding':
        return DRIVER, SETTINGS
    if name == 'decoding':
        return 'validation/studio/decoding.js', DECODING
    if name == 'capture':
        return 'validation/studio/capture.js', CAPTURE
    raise ValueError('unknown media profile')


def plan():
    return list(schedule({'variants': 'AB'}))


def hashes(base, name='encoding'):
    driver, _ = profile(name)
    return {side: {name: sha(root / name) for name in files}
            for side, root, files in [('A', base, PAGE), ('B', ROOT, PAGE), ('probe', ROOT, [driver, *PROBE])]}


def run(browser, source, name='encoding'):
    driver, settings = profile(name)
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        index, css, script = PAGE
        shutil.copyfile(source / css, root / 'console.css')
        code = (source / script).read_text()
        if name == 'encoding':
            # Expose the existing function only in the private measurement copy.
            marker = '  function base64(data) {'
            if code.count(marker) != 1:
                raise ValueError('unknown Studio encoder')
            code = code.replace(marker, '  window.mediaEncode = base64;\n' + marker)
        elif name == 'decoding':
            marker = '  function playAudio(frame) {'
            if code.count(marker) != 1:
                raise ValueError('unknown Studio playback API')
            code = code.replace(marker, '  window.mediaPlay = playAudio; window.mediaBoundary = playback.boundary;\n' + marker)
        (root / 'console.js').write_text(code)
        (root / 'media.js').write_text('window.mediaSettings = ' + json.dumps(settings) + ';\n'
                                       + (ROOT / driver).read_text())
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


def collect(base, browser, name):
    _, settings = profile(name)
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    host = dict(os=platform.platform(), cpu=cpu, processors=os.cpu_count(), arch=platform.machine(),
                browser=subprocess.check_output([browser, '--version'], text=True).strip(), executable=sha(browser))
    data = dict(profile=name, host=host, hashes=hashes(base, name), settings=settings, rows=[])
    for block, side in plan():
        row = run(browser, base if side == 'A' else ROOT, name)
        data['rows'].append(dict(block=block, side=side, **row))
        print(block, side, [round(statistics.mean(v['ms']), 3) for v in row['results'].values()], flush=True)
    if hashes(base, name) != data['hashes'] or sha(browser) != host['executable']:
        raise ValueError('media sources or browser changed during collection')
    return data


def valid(values, samples):
    return len(values) == samples and all(type(v) in (int, float) and math.isfinite(v) and v > 0 for v in values)


def check_capture(side, spec, result):
    samples = spec['rate'] * spec['seconds']
    blocks = math.ceil(samples / 128)
    if (samples != result['samples'] or result['blocks'] != blocks
            or not valid(result['stopMs'], CAPTURE['samples'])
            or any(total < stop for total, stop in zip(result['ms'], result['stopMs'], strict=True))):
        raise ValueError('incomplete microphone measurement')
    # Count explicit typed arrays separately from elapsed time. Views share storage.
    if side == 'A':
        arrays = blocks + 2
        allocated = 8 * samples + 32000 * spec['seconds']
    else:
        arrays = 1
        allocated = 4 * (4096 + math.ceil(spec['rate'] / 16000))
        size = 0
        while size < 32000 * spec['seconds']:
            size = min(480000, max(8192, 2 * size))
            arrays += 1
            allocated += size
    if result['arrays'] != arrays or result['allocated'] != allocated:
        raise ValueError('unexpected capture allocation count')


def summarize(data):
    mode = data.get('profile', 'encoding')
    driver, settings = profile(mode)
    host, sources = data['host'], data['hashes']
    if data['settings'] != settings or not host['browser'] or not re.fullmatch('[a-f0-9]{64}', host['executable']):
        raise ValueError('unsupported media measurement settings')
    for side, names in [('A', PAGE), ('B', PAGE), ('probe', [driver, *PROBE])]:
        if set(sources[side]) != set(names) or not all(
                re.fullmatch('[a-f0-9]{64}', digest) for digest in sources[side].values()):
            raise ValueError('invalid source hashes')
    if [k for k in PAGE if sources['A'][k] != sources['B'][k]] != [PAGE[2]]:
        raise ValueError('expected a change to JavaScript alone')
    for expected, row in zip(plan(), data['rows'], strict=True):
        if expected != (row['block'], row['side']) or set(row['results']) != set(settings['cases']):
            raise ValueError('unpaired media runs')
        if row['native'] is not True:
            raise ValueError('requires native Uint8Array Base64 support')
        for name, result in row['results'].items():
            spec = settings['cases'][name]
            if not valid(result['ms'], settings['samples']):
                raise ValueError('invalid timed batch')
            if mode == 'capture':
                check_capture(row['side'], spec, result)
            elif (any(result[k] != v for k, v in spec.items())
                  or result['checked'] != spec['operations'] * (settings['samples'] + settings['warmup'])):
                raise ValueError('incomplete media check')
    summary = {}
    for name, spec in settings['cases'].items():
        for key in (['ms', 'stopMs'] if mode == 'capture' else ['ms']):
            scale = 1 if mode == 'capture' else 1000 / spec['operations']
            a, b = [[scale * statistics.mean(r['results'][name][key]) for r in data['rows'] if r['side'] == side]
                    for side in 'AB']
            ratios = [sum(a[i:i+2]) / sum(b[i:i+2]) for i in range(0, 6, 2)]
            label = name if key == 'ms' else name + '-stop'
            summary[label] = a, b, ratios
            print(label, *(f'{statistics.mean(v):.3f} [{min(v):.3f}, {max(v):.3f}]' for v in summary[label]))
    return summary


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='unaltered baseline checkout')
    parser.add_argument('--browser', type=Path, help='Chrome or Chromium executable')
    parser.add_argument('--profile', choices=['encoding', 'capture', 'decoding'], help='collection only')
    args = parser.parse_args()
    if (args.profile and not args.base) or bool(args.base) != bool(args.browser) or (args.base and args.file.exists()):
        parser.error('collect with both --base and --browser and a new file, or verify an existing file')
    if args.base:
        output = collect(args.base.resolve(), args.browser.resolve(), args.profile or 'encoding')
        summarize(output)
        encoded = json.dumps(output, ensure_ascii=False, allow_nan=False) + '\n'
        privacy_check('media', encoded.encode())
        args.file.parent.mkdir(exist_ok=True, parents=True)
        with args.file.open('x') as file:
            file.write(encoded)
    else:
        summarize(parse_json('media', privacy_check('media', args.file.read_bytes())))
