"""Reject invalid or incomplete comparisons of the Studio media paths."""
import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_media as media


class MediaMeasurementTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = media.ROOT / 'reports/performance-audit/studio-media-2027-01-01/browser.json'
        cls.data = media.parse_json(path.name, media.privacy_check(path.name, path.read_bytes()))

    def test_complete_comparison(self):
        with redirect_stdout(StringIO()):
            results = media.summarize(self.data)
        self.assertEqual(set(media.SETTINGS['cases']), set(results))
        for a, b, ratios in results.values():
            self.assertEqual((6, 6, 3), (len(a), len(b), len(ratios)))

    def test_rejects_missing_controls_or_unchecked_payloads(self):
        for mutate in [lambda d: d['rows'].pop(),
                       lambda d: d['rows'][0].update(native=False),
                       lambda d: d['settings']['cases']['encode-640'].update(operations=1),
                       lambda d: d['hashes']['B'].update(d['hashes']['A']),
                       lambda d: d['hashes']['probe'].pop(media.DRIVER),
                       lambda d: d['rows'][0]['results']['file-600000'].update(checked=0),
                       lambda d: d['rows'][1]['results']['encode-480000']['ms'].pop(),
                       lambda d: d['rows'][1]['results']['file-65536']['ms'].__setitem__(1, -1)]:
            data = copy.deepcopy(self.data)
            mutate(data)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                media.summarize(data)

    def test_capture_checks_the_complete_utterance_and_stop_times(self):
        path = media.ROOT / 'reports/performance-audit/studio-capture-2027-01-01/browser.json'
        original = media.parse_json(path.name, media.privacy_check(path.name, path.read_bytes()))
        with redirect_stdout(StringIO()):
            self.assertEqual(8, len(media.summarize(original)))
        for mutate in [lambda d: d.update(profile='encoding'),
                       lambda d: d['rows'][0]['results']['48k'].update(blocks=1),
                       lambda d: d['rows'][0]['results']['44k']['stopMs'].pop(),
                       lambda d: d['rows'][1]['results']['short']['stopMs'].__setitem__(0, 1e8),
                       lambda d: d['rows'][0]['results']['96k'].update(arrays=0),
                       lambda d: d['rows'][1]['results']['44k'].update(allocated=0)]:
            data = copy.deepcopy(original)
            mutate(data)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                media.summarize(data)

    def test_decoding_checks_all_samples_and_retains_fallback_runs(self):
        path = media.ROOT / 'reports/performance-audit/studio-decoding-2027-01-02/browser.json'
        data = media.parse_json(path.name, media.privacy_check(path.name, path.read_bytes()))
        with redirect_stdout(StringIO()):
            summary = media.summarize(data)
        self.assertEqual(set(media.DECODING['cases']), set(summary))
        for name, field, change in [('burst-5s', 'packets', 249), ('stereo-5s', 'channels', 1),
                                    ('mono-20ms', 'checked', 0), ('legacy-burst', 'fallback', False)]:
            invalid = copy.deepcopy(data)
            invalid['rows'][0]['results'][name][field] = change
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                media.summarize(invalid)
