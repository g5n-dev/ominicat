#!/usr/bin/env python3
"""Run isolated Chromium checks against the local server with a temporary Studio overlay."""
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


ECHO = 'host: 127.0.0.1\nport: 0\nstages:\n  - type: echo\n'
JAVA_ARGS = ['-Xms512m', '-Xmx512m']


@contextmanager
def launch(folder, yaml, root):
    config = folder / 'runtime.yaml'
    config.write_text(yaml)
    jar = root / 'ominicat-server/target/ominicat-server.jar'
    cmd = ['java', *JAVA_ARGS, '-cp', os.pathsep.join(map(str, [folder, jar])),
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


AUDIO_FLAGS = ['--mute-audio', '--use-fake-device-for-media-stream', '--autoplay-policy=no-user-gesture-required']


def run(browser, driver, modes, *, root=ROOT, yaml=ECHO, timeout=12):
    # Keep the load event open until real network and audio events have fired.
    done = Event()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == '/wait':
                done.wait(timeout)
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
        (web / 'index.html').write_text((root / PAGE[0]).read_text().replace('</body>', image + '</body>'))
        script = (ROOT / 'validation/studio' / (driver + '.js')).read_text()
        (web / 'console.js').write_text(script + '\n' + (root / PAGE[2]).read_text())
        thread = Thread(target=wait.serve_forever, daemon=True)
        thread.start()
        rows = []
        try:
            with launch(folder, yaml, root) as origin:
                for mode in modes:
                    done.clear()
                    cmd = [browser, *FLAGS, *AUDIO_FLAGS,
                           '--user-data-dir=' + str(folder / mode), origin + '/?' + mode]
                    dom = subprocess.check_output(cmd, text=True, timeout=timeout + 23, stderr=subprocess.DEVNULL)
                    match = re.search(rf'<pre id="{driver}-result">([^<]*)</pre>', dom)
                    if not match:
                        raise ValueError('missing Studio result', driver, mode)
                    rows.append(json.loads(html.unescape(match[1])))
        finally:
            done.set()
            wait.shutdown()
            thread.join()
        return rows
