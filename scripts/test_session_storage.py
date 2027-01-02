from copy import deepcopy
import unittest

import session_storage as storage


def load(feature=17):
    path = storage.ROOT / 'reports/performance-audit/session-storage-2027-01-02' / f'java{feature}.json'
    return storage.parse_json('storage', storage.privacy_check('storage', path.read_bytes()))


class SessionStorageTests(unittest.TestCase):
    def test_all_runtimes_use_identical_builds_and_release_each_array(self):
        previous = None
        for feature in storage.RUNTIMES:
            report = load(feature)
            storage.validate(report, feature)
            self.assertEqual(96, len(report['rows']))
            same = {k: report[k] for k in ('baseCommit', 'probeSha256', 'variants', 'fixtures')}
            if previous is not None:
                self.assertEqual(previous, same)
            previous = same
            with self.assertRaises(ValueError):
                storage.validate(report, 21 if feature == 17 else 17)

    def test_either_retained_array_or_active_bookkeeping_invalidates_the_sample(self):
        report = load()
        for key, value in (('frameSlots', 16), ('stageSlots', 16), ('operations', True),
                           ('operations', 0), ('cycleNs', 0), ('cycleP99Ns', 1)):
            with self.subTest(key=key):
                damaged = deepcopy(report)
                damaged['rows'][1][key] = value
                with self.assertRaises(ValueError):
                    storage.validate(damaged, 17)

    def test_altered_source_or_missing_control_is_rejected(self):
        report = load()
        altered = deepcopy(report)
        source = storage.SOURCE + 'SessionQueue.java'
        altered['variants']['B']['sources'][source] = altered['variants']['A']['sources'][source]
        with self.assertRaises(ValueError):
            storage.validate(altered, 17)
        report['rows'].pop()
        with self.assertRaises(ValueError):
            storage.validate(report, 17)
