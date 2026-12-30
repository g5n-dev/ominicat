#!/usr/bin/env python3
"""Verify interrupt ordering with native Chromium audio scheduling and the local echo server."""
import argparse
import json

from studio_browser import run


def verify(browser):
    rows = run(browser, 'interrupt', ('raw', 'envelope'))
    if rows != [dict(envelope=e, audio=2, acknowledgments=2, scheduled=[-.5]) for e in (False, True)]:
        raise ValueError('unexpected playback across interruption', rows)
    return rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', help='path to a Chromium executable')
    print(json.dumps(verify(parser.parse_args().browser)))
