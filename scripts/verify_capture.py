#!/usr/bin/env python3
"""Exercise Studio's audio worklet in Chromium with a synthetic, offline audio graph."""
import argparse
import html
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import subprocess
import tempfile
from threading import Event, Thread

from paired_studio import FLAGS, PAGE, ROOT


def module():
    js = (ROOT / PAGE[2]).read_text()
    start = js.index('  function installMicrophone()')
    end = js.index('\n  }', start) + len('\n  }')
    source = js[start:end]
    marker = "registerProcessor('ominicat-capture', Capture);"
    if source.count(marker) != 1:
        raise ValueError('unknown capture worklet')
    # Mark termination on the same port as the last block. Reads start only
    # after the offline renderer has consumed 17 seconds of input.
    return source.replace(marker, """registerProcessor('ominicat-capture', class extends Capture {
      process(inputs) {
        const running = super.process(inputs);
        if (!running) this.port.postMessage('finished');
        return running;
      }
    });""") + '\ninstallMicrophone();'


def verify(browser):
    script = 'window.micModule = ' + json.dumps(module()) + ';\n' + (ROOT / 'validation/studio/worklet.js').read_text()
    # A loopback origin permits native audio worklet loading. Hold the final
    # page load event until the asynchronous offline render has produced a result.
    done = Event()
    page = (b'<!doctype html><meta charset="utf-8"><pre id="result">pending</pre>'
            b'<img src="/wait"><script src="/check.js"></script>')

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == '/':
                data, mime = page, 'text/html'
            elif self.path == '/check.js':
                data, mime = script.encode(), 'text/javascript'
            else:
                if self.path == '/done':
                    done.set()
                elif self.path == '/wait':
                    done.wait(20)
                self.send_response(204)
                self.end_headers()
                return
            self.send_response(200)
            self.send_header('Content-Type', mime + '; charset=utf-8')
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *args):
            pass

    with tempfile.TemporaryDirectory() as temp, ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            cmd = [browser, *FLAGS, '--mute-audio', '--user-data-dir=' + temp,
                   f'http://127.0.0.1:{server.server_port}/']
            dom = subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL, timeout=45)
        finally:
            done.set()
            server.shutdown()
            thread.join()
    match = re.search(r'<pre id="result">([^<]*)</pre>', dom)
    if not match or match[1] == 'pending':
        raise ValueError('missing worklet result')
    rows = json.loads(html.unescape(match[1]))
    if not isinstance(rows, list) or [row['rate'] for row in rows] != [44100, 48000]:
        raise ValueError('unexpected worklet result', rows)
    for row in rows:
        if row['count'] != row['rate'] * 15 or row['length'] != row['rate'] * 17 or row['blocks'] < 1:
            raise ValueError('unexpected sample count')
    return rows


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', type=Path, help='path to a Chromium browser executable')
    print(json.dumps(verify(parser.parse_args().browser), indent=2))
