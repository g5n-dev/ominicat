/* Real Studio handlers and DOM with prerecorded synthetic arrays. No device,
   network or audio output. Timings omit sample arrival and the worklet itself. */
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const check = (ok, message) => { if (!ok) throw new Error(message); };
  const settings = window.mediaSettings;
  const sent = [];
  let socket, port, rate, track;
  window.requestAnimationFrame = () => 1;
  window.fetch = async () => ({ok: false, status: 503});
  window.WebSocket = class {
    static OPEN = 1;
    constructor() { socket = this; this.readyState = 1; this.bufferedAmount = 0; }
    send(json) { sent.push(json); }
    close() { this.readyState = 3; }
  };
  Object.defineProperty(navigator, 'mediaDevices', {value: {getUserMedia: async () => {
    const device = {active: true, stop() { this.active = false; }};
    track = device;
    return {getTracks: () => [device]};
  }}});
  class Node {
    connect() {}
    disconnect() {}
  }
  window.AudioWorkletNode = class extends Node {
    constructor() {
      super(); this.port = {close() {}}; port = this.port;
    }
  };
  window.AudioContext = class {
    constructor() {
      this.sampleRate = rate;
      this.state = 'running';
      this.destination = {};
      this.audioWorklet = {addModule: async () => {}};
    }
    createMediaStreamSource() { return new Node(); }
    createGain() { return Object.assign(new Node(), {gain: {}}); }
    async close() { this.state = 'closed'; }
  };

  function reference(input) {
    const count = Math.floor(input.length * 16000 / rate);
    const bytes = new Uint8Array(2 * count), pcm = new DataView(bytes.buffer);
    for (let i = 0; i < count; ++i) {
      const from = Math.floor(i * rate / 16000);
      const to = Math.min(input.length, Math.max(from + 1, Math.floor((i + 1) * rate / 16000)));
      let sum = 0;
      for (let j = from; j < to; ++j) sum += input[j];
      const value = Math.max(-1, Math.min(1, sum / (to - from)));
      pcm.setInt16(2 * i, Math.round(value * (value < 0 ? 32768 : 32767)), true);
    }
    return bytes.toBase64();
  }

  async function run() {
    const results = {};
    const f32 = Float32Array, u8 = Uint8Array;
    $('connect').click(); socket.onopen();
    check(sent.length === 1, 'missing start'); sent.length = 0;
    $('use-envelope').checked = true;
    for (const [name, spec] of Object.entries(settings.cases)) {
      rate = spec.rate;
      const input = Float32Array.from({length: rate * spec.seconds}, (_, i) => ((i * 257) % 383 - 191) / 153);
      const expected = reference(input);
      const makeBlocks = () => {
        const events = [];
        for (let start = 0; start < input.length; start += 128) {
          events.push({data: new Float32Array(input.subarray(start, start + 128))});
        }
        return events;
      };
      const blocks = makeBlocks();
      async function trial(events) {
        port = null;
        await $('record').onclick();
        check(track.active && port && port.onmessage, 'no recording');
        const begin = performance.now();
        for (let i = 0; i < events.length; ++i) port.onmessage(events[i]);
        const stop = performance.now();
        await $('record').onclick();
        const finish = performance.now();
        check(!track.active && !port.onmessage && sent.length === 2, 'not settled');
        const audio = JSON.parse(sent[0]), end = JSON.parse(sent[1]);
        check(audio.type === 'envelope' && audio.frame.type === 'audio'
          && audio.frame.data === expected && audio.frame.channels === 1 && audio.frame.sampleRate === 16000
          && end.type === 'envelope' && end.frame.type === 'turn_end' && audio.turnId === end.turnId
          && audio.correlationId === end.correlationId, 'invalid samples or turn');
        sent.length = 0;
        return [finish - begin, finish - stop];
      }
      for (let i = 0; i < settings.warmup; ++i) await trial(blocks);
      const ms = [], stopMs = [];
      for (let i = 0; i < settings.samples; ++i) {
        const [total, end] = await trial(blocks);
        ms.push(total); stopMs.push(end);
      }
      // Separate untimed accounting of direct arrays created by Studio, including
      // typed array slices. Views and synthetic input blocks own no counted bytes.
      let allocated = 0, arrays = 0;
      function tracked(Base) {
        return class extends Base {
          constructor(...args) {
            super(...args);
            if (!(args[0] instanceof ArrayBuffer) && this.byteLength) {
              allocated += this.byteLength;
              ++arrays;
            }
          }
        };
      }
      try {
        window.Float32Array = tracked(f32);
        window.Uint8Array = tracked(u8);
        const events = makeBlocks();
        allocated = 0; arrays = 0;
        await trial(events);
      } finally { window.Float32Array = f32; window.Uint8Array = u8; }
      results[name] = {ms, stopMs, allocated, arrays, blocks: blocks.length, samples: input.length};
    }
    return {native: typeof u8.prototype.toBase64 === 'function', results};
  }
  function done(value) {
    const result = document.createElement('pre');
    result.id = 'result'; result.textContent = JSON.stringify(value);
    document.body.replaceChildren(result);
  }
  window.addEventListener('load', () => run().then(done, error => done({error: String(error)})));
})();
