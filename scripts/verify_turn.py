#!/usr/bin/env python3
"""Measure native bufferedAmount changes around Studio's local turn budget."""
import argparse
import json

from studio_browser import run


def verify(browser):
    short, exact = run(browser, 'turn', ('short', 'exact'))
    for row in (short, exact):
        if row['payload'] != len(json.dumps(dict(type='text', text='合计 € 😀'),
                                              ensure_ascii=False, separators=(',', ':')).encode()):
            raise ValueError('wrong UTF-8 size', row)
        if row['boundary'] != len(b'{"type":"turn_end"}'):
            raise ValueError('wrong boundary size', row)
    if (short['shortage'] != 1 or short['sent'] != ['start'] or not short['retained']
            or short['nativeDelta'] != 0):
        raise ValueError('partial turn accepted', short)
    if (exact['shortage'] != 0 or exact['sent'] != ['start', 'text', 'turn_end'] or exact['retained']
            or exact['nativeDelta'] != exact['payload'] + exact['boundary']):
        raise ValueError('exact fit failed', exact)
    return [short, exact]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', help='path to a Chromium executable')
    print(json.dumps(verify(parser.parse_args().browser)))
