#!/usr/bin/env python3
"""Check that the final PCM plays across a requested clean WebSocket close."""
import argparse
import json

from studio_browser import ROOT
from studio_voice import exercise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser')
    args = parser.parse_args()
    for packet_ms in (0, 20):
        for finish in ('upload', 'playing'):
            # Deliver the final five seconds in a burst so the socket can
            # drain while almost all of that audio remains in Web Audio.
            result = exercise(args.browser, ROOT, packet_ms, pacing='burst', published=True, finish=finish)
            print(json.dumps(dict(chunks=bool(packet_ms), finish=finish, **result)), flush=True)


if __name__ == '__main__':
    main()
