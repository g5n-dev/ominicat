import contextlib
from copy import deepcopy
import io
from pathlib import Path
import tempfile
import unittest

import paired_studio_voice as voice


def report(profile='delivery'):
    rows = []
    for block, side, packet_ms in voice.plan(profile):
        records = []
        for samples in (2400, 2400, 120000, 120000):
            frames = samples // (24 * packet_ms) if packet_ms else 1
            delay = 0
            if samples == 120000:
                delay = 5000 if profile == 'held' or packet_ms == 0 else 120
            records.append(dict(sentMs=1, textMs=2, audioMs=3 + delay, firstMs=4 + delay,
                                plannedMs=4 + delay,
                                wireMs=6 + delay, handledMs=7 + delay, feedMs=8 + delay, reads=2,
                                endedMs=10 + delay + samples / 24, gapMs=0,
                                frames=frames, buffers=frames, ended=samples))
        rows.append(dict(block=block, side=side, records=records))
    before = {name: 'a' * 64 for name in voice.FILES}
    after = {**before, voice.PAGE[2]: 'b' * 64, voice.JAR: 'b' * 64}
    if voice.PROFILES[profile].published:
        before = {name: 'a' * 64 for name in voice.EXAMPLES}
        before[voice.STREAMING] = 'b' * 64
        after = before.copy()
    return dict(host=dict(jvm=['java version "17.0"'], browser='test'), settings=voice.PROFILES[profile].settings(),
                profile=profile,
                hashes=dict(before=before, after=after, probe={name: 'c' * 64 for name in voice.PROBE}), rows=rows)


class VoiceBrowserTest(unittest.TestCase):
    def test_exclusively_local(self):
        conf = voice.fixture(voice.ROOT, 4080, 20)
        self.assertEqual(conf.count('baseUrl: http://127.0.0.1:4080/v1'), 3)
        self.assertNotIn('apiKeyEnv: OPENAI_API_KEY', conf)
        self.assertIn('\n      pcmChunkMillis: "20"', conf)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'config' / 'voice.yaml'
            path.parent.mkdir()
            path.write_text((voice.ROOT / 'config/voice.yaml').read_text() + '\nbaseUrl: http://other.invalid\n')
            with self.assertRaises(ValueError):
                voice.fixture(Path(tmp), 4080, 0)

    def test_paired_page_profiles(self):
        for profile in ('paced', 'burst'):
            data = report(profile)
            with contextlib.redirect_stdout(io.StringIO()):
                voice.summarize(data)
            data['rows'][0]['records'][-1]['frames'] = 1
            with self.assertRaises(ValueError):
                voice.summarize(data)

    def test_oracles(self):
        data = report()
        with contextlib.redirect_stdout(io.StringIO()):
            voice.summarize(data)
        for patch in [dict(frames=1), dict(ended=119999), dict(reads=0), dict(feedMs=5), dict(buffers=251), dict(plannedMs=3),
                      dict(endedMs=float('nan')), dict(textMs=0), dict(upload='excluded')]:
            copy = deepcopy(data)
            copy['rows'][1]['records'][-1].update(patch)
            with self.assertRaises(ValueError):
                voice.summarize(copy)
        data['hashes']['after'][voice.SHARED[0]] = 'b' * 64
        with self.assertRaises(ValueError):
            voice.summarize(data)

    def test_both_published_examples_run_locally_on_one_build(self):
        for packet_ms in (0, 20):
            conf = voice.fixture(voice.ROOT, 4040, packet_ms, published=True)
            self.assertEqual(conf.count('baseUrl: http://127.0.0.1:4040/v1'), 3)
            self.assertNotIn('apiKeyEnv: OPENAI_API_KEY', conf)
            self.assertEqual('queueCapacity: 512' in conf, bool(packet_ms))
            self.assertEqual(conf.count('providerQueueCapacity:'), 3 if packet_ms else 0)
        data = report('examples')
        with contextlib.redirect_stdout(io.StringIO()):
            voice.summarize(data)
        for key in (voice.JAR, voice.PAGE[2], voice.STREAMING):
            bad = deepcopy(data)
            bad['hashes']['after'][key] = 'c' * 64
            with self.assertRaises(ValueError):
                voice.summarize(bad)
        data['rows'][0]['records'][2]['frames'] = 250
        with self.assertRaises(ValueError):
            voice.summarize(data)

    def test_held_pcm_waits_for_the_full_reply_in_both_examples(self):
        data = report('held')
        with contextlib.redirect_stdout(io.StringIO()):
            voice.summarize(data)
        for side in ('A', 'B'):
            bad = deepcopy(data)
            row = next(row for row in bad['rows'] if row['side'] == side)
            row['records'][voice.WARMUP]['audioMs'] = 4999
            with self.assertRaisesRegex(ValueError, 'before enough PCM'):
                voice.summarize(bad)

    def test_packet_length_is_the_only_change_to_the_interactive_example(self):
        standard = voice.fixture(voice.ROOT, 4040, 20, published=True)
        for packet_ms in (10, 100):
            self.assertEqual(standard.replace('pcmChunkMillis: "20"', f'pcmChunkMillis: "{packet_ms}"'),
                             voice.fixture(voice.ROOT, 4040, packet_ms, published=True))
        with self.assertRaises(ValueError):
            voice.fixture(voice.ROOT, 4040, 30, published=True)

    def test_packet_counts_and_earliest_available_audio_for_each_http_period(self):
        for profile, minimum in [('peer-10', (20, 10, 100)), ('peer-40', (40, 40, 120))]:
            data = report(profile)
            with contextlib.redirect_stdout(io.StringIO()):
                voice.summarize(data)
            self.assertEqual(18, len(data['rows']))
            self.assertEqual([20, 10, 100], data['settings']['chunkMillis'])
            for index, frames in enumerate((250, 500, 50)):
                row = data['rows'][index]['records'][-1]
                self.assertEqual(frames, row['frames'])
                for change in [dict(frames=frames - 1), dict(audioMs=minimum[index] - 1)]:
                    bad = deepcopy(data)
                    bad['rows'][index]['records'][-1].update(change)
                    with self.assertRaises(ValueError), contextlib.redirect_stdout(io.StringIO()):
                        voice.summarize(bad)
            data['settings']['peerMillis'] = 5
            with self.assertRaises(ValueError):
                voice.summarize(data)
