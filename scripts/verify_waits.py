#!/usr/bin/env python3
"""Force a close to beat a delayed timer and check an overlapping ACK and END."""
import argparse
import json

from studio_browser import run


def verify(browser):
    rows = run(browser, 'waits', ['normal', 'late'], timeout=32)
    for index, row in enumerate(rows):
        if (row['sent'] != [['start', 'interrupt', 'end'], ['start', 'end']]
                or row['closed'] != [1000, 1000] or row['held'] != 2 * index
                or row['timeout'] != bool(index) or row['alarms'] != 1):
            raise ValueError('incorrect deadline or recovery', rows)
        if index and not 15000 <= row['elapsed'] < 27000:
            raise ValueError('late close missed the selected interval', row)
    return rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', help='path to a Chromium executable')
    print(json.dumps(verify(parser.parse_args().browser)))
