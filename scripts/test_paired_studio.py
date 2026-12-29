"""Reject unpaired DOM measurements and broken focus or invalidation controls."""
import copy
from contextlib import redirect_stdout
from io import StringIO
import unittest

import paired_studio as studio


class StudioMeasurementTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = studio.ROOT / 'reports/performance-audit/studio-board-2026-12-29/browser.json'
        cls.data = studio.parse_json(path.name, studio.privacy_check(path.name, path.read_bytes()))

    def test_preserves_idle_card_identity_and_updates_changed_pages(self):
        out = StringIO()
        with redirect_stdout(out):
            studio.summarize(self.data)
        self.assertEqual(8, len(out.getvalue().splitlines()))
        self.assertEqual(36, len(self.data['rows']))

    def test_refuses_missing_or_stale_data(self):
        for mutate in [lambda d: d['rows'].pop(),
                       lambda d: d['settings'].update(operations=1),
                       lambda d: d['hashes']['B'].pop(studio.PAGE[2]),
                       lambda d: d['hashes']['B'].update(d['hashes']['C']),
                       lambda d: d['rows'][0]['results']['idle']['ms'].pop(),
                       lambda d: d['rows'][1]['results']['metadata'].update(sameDetail=False),
                       lambda d: d['rows'][5]['results']['frame'].update(returnedFocus=True),
                       lambda d: d['rows'][1]['results']['idle'].update(inserted=3),
                       lambda d: d['rows'][1]['results']['append'].update(inserted=0)]:
            data = copy.deepcopy(self.data)
            mutate(data)
            with self.assertRaises(ValueError), redirect_stdout(StringIO()):
                studio.summarize(data)
