#!/usr/bin/env python3
"""Hold a local provider open across Studio's two-minute final drain and verify manual recovery."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
from threading import Event, Thread

from studio_browser import run


def check(browser):
    release, requests = Event(), []

    class Hold(BaseHTTPRequestHandler):
        def do_POST(self):
            count = int(self.headers['Content-Length'])
            body = json.loads(self.rfile.read(count))
            if (self.path != '/v1/chat/completions' or self.headers.get('Authorization')
                    or body['messages'][-1]['content'] != 'hold'):
                self.send_error(400)
                return
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.end_headers()
            self.wfile.write(b': waiting\n\n')
            requests.append(self.path)
            release.wait(180)

        def log_message(self, *args):
            pass

    with ThreadingHTTPServer(('127.0.0.1', 0), Hold) as peer:
        config = f'''host: 127.0.0.1
port: 0
maxSessions: 1
idleTimeoutSeconds: 180
stages:
  - type: openai-chat
    options:
      model: synthetic
      apiKeyEnv: ""
      baseUrl: http://127.0.0.1:{peer.server_port}/v1
      timeoutSeconds: "180"
'''
        thread = Thread(target=peer.serve_forever, daemon=True)
        thread.start()
        try:
            result, = run(browser, 'drain', ['hold'], yaml=config, timeout=145)
        finally:
            release.set()
            peer.shutdown()
            thread.join()
    if (len(requests) != 1 or result.get('sent') != [['start', 'text', 'turn_end', 'end'], ['start', 'end']]
            or not 120000 <= result['elapsed'] < 145000):
        raise ValueError('drain timeout or manual recovery failed', result)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('browser', type=Path)
    print(json.dumps(check(parser.parse_args().browser.resolve())))
