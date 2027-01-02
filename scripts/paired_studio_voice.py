#!/usr/bin/env python3
"""Observe synthetic turns from the Studio stop button to native audio scheduling and completion."""
import argparse
import json
import math
from pathlib import Path
import re
import statistics
import subprocess

from paired_workload import ROOT, environment, parse_json, privacy_check, schedule, sha
from studio_browser import AUDIO_FLAGS, FLAGS, JAVA_ARGS, PAGE
from studio_voice import KEYS, SAMPLES, STREAMING, WARMUP, exercise, fixture

SETTINGS = dict(warmup=WARMUP, samples=SAMPLES, pcmMillis=5000, chunkMillis=20, captureMillis=240,
                flags=[*FLAGS, *AUDIO_FLAGS], java=JAVA_ARGS)
SERVER = 'ominicat-server/'
PROVIDERS = 'ominicat-providers/src/main/java/io/ominicat/providers/'
JAR = SERVER + 'target/ominicat-server.jar'
SHARED = ['config/voice.yaml', SERVER + 'src/main/java/io/ominicat/server/WebSocketEndpoint.java',
          SERVER + 'src/main/java/io/ominicat/server/WebSocketWrites.java',
          SERVER + 'src/main/java/io/ominicat/server/DeadlineStage.java',
          PROVIDERS + 'SpeechFactory.java', PROVIDERS + 'SpeechPcm.java', *PAGE[:2]]
PROBE = ['validation/studio/voice.js', 'scripts/studio_voice.py', 'scripts/paired_studio_voice.py', 'scripts/studio_browser.py',
         'scripts/paired_studio.py', 'scripts/paired_workload.py']
FILES = [*SHARED, PAGE[2], JAR]
EXAMPLES = [*FILES, STREAMING, *[PROVIDERS + name + '.java' for name in (
    'ChatFactory', 'TranscriptionFactory', 'SpeechTurn', 'QueuedProvider', 'ProviderTimers', 'QueueDeadline',
    'ProviderTimeout', 'CompatibleClient', 'BodyDeadline', 'ResponseBudget', 'PublisherInputStream')]]
# Delivery isolates chunking on one build before comparing page revisions.
# Paced and burst hold chunking constant. Both example profiles change only the YAML within a pair.
PROFILES = {'delivery': 'ABC', 'paced': 'AB', 'burst': 'AB', 'examples': 'AB', 'held': 'AB'}
EXAMPLE_PROFILES = ('examples', 'held')


def hashes(base, profile):
    files = EXAMPLES if profile in EXAMPLE_PROFILES else FILES
    return {key: {name: sha(path / name) for name in names}
            for key, path, names in [('before', base, files), ('after', ROOT, files), ('probe', ROOT, PROBE)]}


def plan(profile):
    sides = PROFILES[profile]
    for block, side in schedule({'variants': sides}):
        chunks = profile not in ('delivery', *EXAMPLE_PROFILES) or side != 'A'
        yield block, side, chunks


def validate(records, chunks, profile):
    if len(records) != WARMUP + SAMPLES:
        raise ValueError('incomplete browser turns')
    for i, row in enumerate(records):
        count = 2400 if i < WARMUP else 120000
        if (set(row) != set(KEYS) or any(type(v) not in (int, float) or not math.isfinite(v) or v < 0
                                        for v in row.values())
                or any(type(row[key]) is not int for key in KEYS[-4:])
                or not row['reads'] or row['ended'] != count or row['frames'] != (count // 480 if chunks else 1)
                or not 0 < row['buffers'] <= row['frames']):
            raise ValueError('unexpected PCM, sample count or metric')
        if profile == 'held' and i >= WARMUP and row['audioMs'] < SETTINGS['pcmMillis']:
            raise ValueError('PCM arrived before the complete reply was released')
        if not (row['sentMs'] <= row['textMs'] <= row['audioMs'] <= row['firstMs'] <= row['plannedMs']
                <= row['endedMs'] and row['firstMs'] <= row['wireMs'] <= row['handledMs'] <= row['feedMs']
                and row['gapMs'] <= row['endedMs']):
            raise ValueError('invalid browser clock order')


def collect(base, browser, profile):
    host = environment()
    host['browser'] = subprocess.check_output([browser, '--version'], text=True).strip()
    data = dict(host=host, settings=SETTINGS, profile=profile, hashes=hashes(base, profile), rows=[])
    for block, side, chunks in plan(profile):
        source = ROOT if side == PROFILES[profile][-1] else base
        pacing = profile if profile in ('burst', 'held') else 'paced'
        records = exercise(browser, source, chunks, pacing, published=profile in EXAMPLE_PROFILES)
        validate(records, chunks, profile)
        data['rows'].append(dict(side=side, block=block, records=records))
        print(block, side, [round(r['firstMs'], 2) for r in records[WARMUP:]], flush=True)
    if data['hashes'] != hashes(base, profile):
        raise ValueError('source or server changed during collection')
    return data


def summarize(data):
    if data['settings'] != SETTINGS or not data['host']['browser'] or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('unexpected host or settings')
    parts = data['hashes']
    profile = data['profile']
    if profile not in PROFILES:
        raise ValueError('unknown browser workload')
    files = EXAMPLES if profile in EXAMPLE_PROFILES else FILES
    for group, names in [('before', files), ('after', files), ('probe', PROBE)]:
        if set(parts[group]) != set(names) or any(not re.fullmatch('[a-f0-9]{64}', value)
                                                  for value in parts[group].values()):
            raise ValueError('missing or invalid fingerprints')
    before, after = parts['before'], parts['after']
    if profile in EXAMPLE_PROFILES:
        if before != after or before['config/voice.yaml'] == after[STREAMING]:
            raise ValueError('expected two configurations on one Studio build')
    elif (any(before[name] != after[name] for name in SHARED)
          or before[PAGE[2]] == after[PAGE[2]] or before[JAR] == after[JAR]):
        raise ValueError('expected a page-only change in a rebuilt server')
    sides = PROFILES[profile]
    for (block, side, chunks), row in zip(plan(profile), data['rows'], strict=True):
        if (row['block'], row['side']) != (block, side):
            raise ValueError('missing or reordered comparison')
        validate(row['records'], chunks, profile)
    for key in (*KEYS[:11], 'scheduleDelayMs'):
        def value(row):
            return row['firstMs'] - row['audioMs'] if key == 'scheduleDelayMs' else row[key]
        runs = [[statistics.mean(value(r) for r in row['records'][WARMUP:]) for row in data['rows']
                 if row['side'] == side] for side in sides]
        print(key, *(f'{statistics.mean(v):.3f} [{min(v):.3f}, {max(v):.3f}]' for v in runs))
        if key in ('firstMs', 'plannedMs', 'endedMs', 'feedMs'):
            a, last = runs[0], runs[-1]
            ratios = [sum(a[i:i+2]) / sum(last[i:i+2]) for i in range(0, len(a), 2)]
            print(f'A/{sides[-1]} {statistics.mean(ratios):.2f}× [{min(ratios):.2f}, {max(ratios):.2f}]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='baseline checkout with a Java 17 server JAR')
    parser.add_argument('--browser', type=Path, help='Chrome or Chromium executable')
    parser.add_argument('--profile', choices=PROFILES, help='delivery (default), chunk pacing or shipped examples with paced or delayed PCM')
    args = parser.parse_args()
    if args.profile in EXAMPLE_PROFILES:
        if args.base:
            parser.error('compare both examples on the same build without --base')
        args.base = ROOT
    if args.profile and not args.base:
        parser.error('saved results already include their profile')
    if bool(args.base) != bool(args.browser) or (args.base and args.file.exists()):
        parser.error('collect with --base and --browser and a new file, or verify an existing file')
    if args.base:
        output = collect(args.base.resolve(), args.browser.resolve(), args.profile or 'delivery')
        summarize(output)
        encoded = json.dumps(output, ensure_ascii=False, indent=2, allow_nan=False) + '\n'
        privacy_check('studio-voice', encoded.encode())
        args.file.parent.mkdir(exist_ok=True, parents=True)
        with args.file.open('x') as file:
            file.write(encoded)
    else:
        summarize(parse_json('studio-voice', privacy_check('studio-voice', args.file.read_bytes())))
