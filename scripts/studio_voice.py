"""Synthetic ASR, streaming chat and PCM peers for Studio browser tests."""
import base64
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
import struct
from threading import Thread
import time

from studio_browser import run

WARMUP, SAMPLES = 2, 2
STREAMING = 'config/voice-streaming.yaml'


def fixture(root, port, packet_ms, published=False):
    if packet_ms not in (0, 10, 20, 100) or (not published and packet_ms not in (0, 20)):
        raise ValueError('unsupported PCM packet duration')
    chunks = packet_ms != 0
    config = STREAMING if published and chunks else 'config/voice.yaml'
    text = (root / config).read_text()
    if (text.count('apiKeyEnv: OPENAI_API_KEY') != 3 or 'baseUrl:' in text or 'tokenEnv:' in text
            or re.findall(r'^  - type: (.+)$', text, re.M) != [
                'openai-transcribe', 'transcript-gate', 'prompt-template', 'openai-chat', 'openai-speech']):
        raise ValueError('unexpected voice example')
    text = text.replace('\nport: 8080\n', '\nport: 0\n')
    if '\nhost: 127.0.0.1\nport: 0\n' not in text:
        raise ValueError('expected an ephemeral loopback listener')
    text = text.replace('apiKeyEnv: OPENAI_API_KEY', f'apiKeyEnv: ""\n      baseUrl: http://127.0.0.1:{port}/v1')
    text = re.sub(r'^      model: .+$', '      model: synthetic', text, flags=re.M)
    if text.count('model: synthetic') != 3:
        raise ValueError('synthetic models required')
    if published:
        expected = ['64', '64', '320'] if chunks else []
        if (re.findall(r'^      providerQueueCapacity: "(\d+)"$', text, re.M) != expected
                or text.count('\n      providerQueueTimeoutMillis: "30000"') != len(expected)
                or text.count('\n      contentIdleTimeoutMillis: "10000"') != int(chunks)
                or text.count('\n      contentIdleTimeoutMillis: "12000"') != int(chunks)
                or text.count('\n      pcmChunkMillis: "20"') != int(chunks)
                or 'firstSpeechDelimiter:' in text):
            raise ValueError('unexpected voice provider settings')
        if chunks:
            text = text.replace('pcmChunkMillis: "20"', f'pcmChunkMillis: "{packet_ms}"')
    elif chunks:
        text = text.replace('voice: alloy', 'voice: alloy\n      pcmChunkMillis: "20"')
    return text


def exercise(browser, root, packet_ms, pacing, *, published=False, peer_ms=20, finish=None):
    chunks = packet_ms != 0
    if peer_ms not in (10, 20, 40):
        raise ValueError('unsupported HTTP write period')
    write_bytes = peer_ms * 48  # 24 kHz, mono PCM16
    if pacing not in ('paced', 'burst', 'held'):
        raise ValueError('unknown PCM delivery')
    uploads, requests = [], []
    audio = [b''.join(struct.pack('<h', ((i * 37 + turn * 41) % 509) - 254)
                      for i in range(2400 if turn < WARMUP else 120000)) for turn in range(WARMUP + SAMPLES)]

    class Provider(BaseHTTPRequestHandler):
        protocol_version = 'HTTP/1.1'
        disable_nagle_algorithm = True

        def do_POST(self):
            size = int(self.headers['Content-Length'])
            if not 0 < size <= 1048576 or self.headers.get('Authorization'):
                raise ValueError('expected a bounded synthetic request without credentials')
            body = self.rfile.read(size)
            turn, index = divmod(len(requests), 3)
            if self.path != ('/v1/audio/transcriptions', '/v1/chat/completions', '/v1/audio/speech')[index]:
                raise ValueError('provider order')
            requests.append(self.path)
            if index == 0:
                start = body.index(b'RIFF')
                rate = struct.unpack_from('<I', body, start + 24)[0]
                count = struct.unpack_from('<I', body, start + 40)[0]
                raw = body[start+44:start+44+count]
                if (rate != 16000 or len(raw) != count or not 1600 <= count <= 480000
                        or struct.unpack_from('<H', body, start + 22)[0] != 1
                        or not any(v[0] > 4096 for v in struct.iter_unpack('<h', raw))):
                    raise ValueError('microphone input')
                uploads.append(base64.b64encode(raw).decode())
                data = json.dumps({'text': 'question ' + str(turn)}).encode()
                mime = 'application/json'
            elif index == 1:
                request = json.loads(body)
                prompt = request['messages'][1]['content']
                if not request['stream'] or not all('user: question ' + str(i) in prompt for i in range(turn+1)):
                    raise ValueError('chat prompt')
                data = (''.join('data: ' + json.dumps({'choices': [{'delta': {'content': text}}]}) + '\n\n'
                                for text in ('turn ', str(turn))) + 'data: [DONE]\n\n').encode()
                mime = 'text/event-stream'
            else:
                request = json.loads(body)
                if request['input'] != 'turn ' + str(turn) or request['response_format'] != 'pcm':
                    raise ValueError('synthesis text')
                data = audio[turn]
                mime = 'application/octet-stream'
            self.send_response(200)
            self.send_header('Content-Type', mime)
            self.send_header('Content-Length', str(len(data)))
            self.end_headers()
            if index == 2 and turn >= WARMUP and pacing == 'held':
                time.sleep(len(data) / 48000)
            if index != 2 or turn < WARMUP or pacing != 'paced':
                self.wfile.write(data)
                return
            start = time.monotonic()
            for offset in range(0, len(data), write_bytes):
                end = min(len(data), offset + write_bytes)
                time.sleep(max(0, start + end / 48000 - time.monotonic()))
                self.wfile.write(data[offset:end])

        def log_message(self, *args):
            pass

    with ThreadingHTTPServer(('127.0.0.1', 0), Provider) as peer:
        config = fixture(root, peer.server_port, packet_ms, published)
        thread = Thread(target=peer.serve_forever, daemon=True)
        thread.start()
        try:
            mode = f'chunks&packet={packet_ms}' if chunks else 'whole'
            if finish:
                mode += '&finish=' + finish
            rows = run(browser, 'voice', [mode], root=root, yaml=config, timeout=55)
        finally:
            peer.shutdown()
            thread.join()
    result = rows[0]
    if result.get('chunks') != chunks or len(requests) != (WARMUP + SAMPLES) * 3:
        raise ValueError('incomplete browser flow', result.get('error'), len(requests))
    records = result['records']
    if [row.pop('upload') for row in records] != uploads:
        raise ValueError('browser capture and ASR upload differ')
    if finish:
        final = records[-1]
        if not 0 < final['closeMs'] < final['endedMs'] or final['ended'] != 120000:
            raise ValueError('did not play the final response across the close')
        return {k: final[k] for k in ('frames', 'buffers', 'ended', 'firstMs', 'closeMs', 'endedMs')}
    return [{key: row[key] for key in KEYS} for row in records]


KEYS = ('sentMs', 'textMs', 'audioMs', 'firstMs', 'plannedMs', 'wireMs', 'endedMs', 'gapMs',
        'handledMs', 'feedMs', 'reads', 'frames', 'buffers', 'ended')
