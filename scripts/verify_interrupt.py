#!/usr/bin/env python3
"""Verify interrupt ordering with native Chromium audio scheduling and the local echo server."""
import argparse
from contextlib import contextmanager
import html
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
from threading import Event, Thread
import time

from paired_studio import FLAGS, PAGE, ROOT


@contextmanager
def echo(folder):
    config = folder / 'runtime.yaml'
    config.write_text('host: 127.0.0.1\nport: 0\nstages:\n  - type: echo\n')
    jar = ROOT / 'ominicat-server/target/ominicat-server.jar'
    cmd = ['java', '-cp', os.pathsep.join(map(str, [folder, jar])),
           'io.ominicat.server.OminiCat', '--config', str(config)]
    log = folder / 'startup.log'
    with log.open('w') as out, subprocess.Popen(cmd, stdout=out) as server:
        try:
            for _ in range(200):
                match = re.search(r'listening on (http://127\.0\.0\.1:\d+)', log.read_text())
                if match:
                    yield match[1]
                    return
                if server.poll() is not None:
                    break
                time.sleep(.05)
            raise RuntimeError('build the server JAR before running the Studio check')
        finally:
            server.terminate()
            try:
                server.wait(10)
            except subprocess.TimeoutExpired:
                server.kill()


def verify(browser):
    # Keep the load event open until real network and audio events have fired.
    done = Event()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == '/wait':
                done.wait(12)
            elif self.path == '/done':
                done.set()
            self.send_response(204)
            self.end_headers()

        def log_message(self, *args):
            pass

    with tempfile.TemporaryDirectory() as temp, ThreadingHTTPServer(('127.0.0.1', 0), Handler) as wait:
        folder = Path(temp)
        web = folder / 'web'
        web.mkdir()
        image = f'<img hidden id="waiting" src="http://127.0.0.1:{wait.server_port}/wait">'
        (web / 'index.html').write_text((ROOT / PAGE[0]).read_text().replace('</body>', image + '</body>'))
        driver = (ROOT / 'validation/studio/interrupt.js').read_text()
        (web / 'console.js').write_text(driver + '\n' + (ROOT / PAGE[2]).read_text())
        thread = Thread(target=wait.serve_forever, daemon=True)
        thread.start()
        rows = []
        try:
            with echo(folder) as origin:
                for mode in ('raw', 'envelope'):
                    done.clear()
                    cmd = [browser, *FLAGS, '--mute-audio', '--autoplay-policy=no-user-gesture-required',
                           '--user-data-dir=' + str(folder / mode), origin + '/?' + mode]
                    dom = subprocess.check_output(cmd, text=True, timeout=35, stderr=subprocess.DEVNULL)
                    match = re.search(r'<pre id="interrupt-result">([^<]*)</pre>', dom)
                    if not match:
                        raise ValueError('missing interrupt playback result', mode)
                    rows.append(json.loads(html.unescape(match[1])))
        finally:
            done.set()
            wait.shutdown()
            thread.join()
        if rows != [dict(envelope=e, audio=2, acknowledgments=2, scheduled=[-.5]) for e in (False, True)]:
            raise ValueError('unexpected playback across interruption', rows)
        return rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', help='path to a Chromium executable')
    print(json.dumps(verify(parser.parse_args().browser)))
