// Synthetic stereo bursts drive the shipped WebSocket handlers. Inspect native
// Web Audio buffers and schedule times without a device or network connection.
(() => {
  'use strict';
  const rate = 24000, total = rate * 3;
  const results = [];
  let socket, current, suspended;

  function check(condition, reason) {
    if (!condition) throw new Error(reason);
  }

  function value(index, channel) {
    return channel ? 32767 - (index * 127 & 65535) : (index * 7919 & 65535) - 32768;
  }

  function frame(start, count) {
    const data = new Uint8Array(count * 4);
    const pcm = new DataView(data.buffer);
    for (let i = 0; i < count; i++) {
      pcm.setInt16(4 * i, value(start + i, 0), true);
      pcm.setInt16(4 * i + 2, value(start + i, 1), true);
    }
    return {type: 'audio', data: btoa(String.fromCharCode(...data)), sampleRate: rate,
      channels: 2, streamId: 'speech', startSample: start};
  }

  window.AudioContext = class {
    constructor() {
      this.native = new OfflineAudioContext(2, total, rate);
      this.destination = this.native.destination;
      this.state = suspended ? 'suspended' : 'running';
      this.currentTime = 0;
      this.frames = 0;
      this.sources = 0;
      this.resumes = 0;
      this.gate = new Promise(resolve => { this.allow = resolve; });
      current = this;
    }
    createBuffer(...args) { return this.native.createBuffer(...args); }
    createBufferSource() {
      const source = this.native.createBufferSource();
      const start = source.start.bind(source);
      source.start = when => {
        check(Math.abs((when - 0.008) * rate - this.frames) < 1e-6, 'schedule gap');
        const buffer = source.buffer;
        check(buffer.sampleRate === rate && buffer.numberOfChannels === 2, 'format');
        for (let c = 0; c < 2; c++) {
          const samples = buffer.getChannelData(c);
          for (let i = 0; i < samples.length; i++) {
            check(samples[i] * 32768 === value(this.frames + i, c), 'sample mismatch');
          }
        }
        start(when);
        this.frames += buffer.length;
        this.sources++;
      };
      return source;
    }
    async resume() { this.resumes++; await this.gate; this.state = 'running'; }
    close() { this.state = 'closed'; return Promise.resolve(); }
  };
  window.WebSocket = class {
    static OPEN = 1;
    constructor() { this.readyState = 1; socket = this; }
    send(data) { this.last = JSON.parse(data); }
    close() { this.readyState = 3; }
  };
  window.fetch = async () => ({ok: false, status: 503});

  async function burst(ms) {
    const size = rate * ms / 1000;
    const message = body => socket.onmessage({data: JSON.stringify(body)});
    message(frame(0, size));
    const context = current;
    check(context.frames === (suspended ? 0 : size), 'first frame delayed');
    for (let index = size; index < total; index += size) message(frame(index, size));
    message({type: 'turn_end'});
    check(context === current && context.state !== 'closed', 'playback restarted');
    if (suspended) {
      check(context.frames === 0 && context.resumes === 1, 'resume gate');
      context.allow();
      for (let i = 0; i < 16; i++) await Promise.resolve();
    }
    check(context.frames === total && context.sources <= 32, 'incomplete burst');
    results.push({ms, suspended, messages: total / size, sources: context.sources, samples: context.frames});
    document.getElementById('interrupt').click();
    check(context.state === 'closed', 'stale context');
    const reply = socket.last;
    check((reply.frame || reply).type === 'interrupt', 'missing interrupt');
    message(reply);
  }

  window.addEventListener('load', async () => {
    const output = document.createElement('pre');
    output.id = 'playback-result';
    document.body.append(output);
    try {
      document.getElementById('debug-tab').click();
      document.getElementById('connect').click();
      socket.onopen();
      for (suspended of [false, true]) {
        for (const duration of [10, 20, 200]) await burst(duration);
      }
      output.textContent = JSON.stringify(results);
    } catch (error) {
      output.textContent = JSON.stringify({error: error.message});
    }
  });
})();
