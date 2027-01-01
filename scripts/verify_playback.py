#!/usr/bin/env python3
"""Check the Studio playback schedule with synthetic PCM and native Chromium audio buffers."""
import argparse
import html
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from paired_studio import FLAGS, PAGE, ROOT


def verify(browser):
    with tempfile.TemporaryDirectory() as temp:
        root = Path(temp)
        for path in PAGE[1:]:
            shutil.copyfile(ROOT / path, root / Path(path).name)
        shutil.copyfile(ROOT / 'validation/studio/playback.js', root / 'playback.js')
        source = (ROOT / PAGE[0]).read_text().replace('href="/console.css"', 'href="console.css"')
        source = source.replace('<script src="/console.js"',
                                '<script src="playback.js"></script><script src="console.js"')
        page = root / 'index.html'
        page.write_text(source)
        dom = subprocess.check_output([browser, *FLAGS, '--mute-audio', '--user-data-dir=' + str(root / 'profile'),
                                       page.as_uri()], text=True, timeout=60)
        match = re.search(r'<pre id="playback-result">([^<]*)</pre>', dom)
        if not match:
            raise ValueError('no playback result')
        rows = json.loads(html.unescape(match[1]))
        if not isinstance(rows, list):
            raise ValueError('playback check failed', rows)
        if [(r['suspended'], r['ms']) for r in rows] != [(s, ms) for s in (False, True) for ms in (10, 20, 200)]:
            raise ValueError('missing burst')
        for row in rows:
            if row['samples'] != 72000 or row['messages'] * row['ms'] != 3000 or not 1 <= row['sources'] <= 32:
                raise ValueError('incomplete PCM schedule')
        return rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', type=Path, help='path to a Chromium browser executable')
    args = parser.parse_args()
    print(json.dumps(verify(args.browser), indent=2))
