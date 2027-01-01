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
