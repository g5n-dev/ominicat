/* Synthetic inputs and a local socket double. Use Studio's own file handler, DOM,
   serialization and queue limits. Never read a file, permission or external URL. */
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const settings = window.mediaSettings;
  const sent = [];
  let socket;
  window.requestAnimationFrame = () => 1;
  window.fetch = async () => ({ok: false, status: 503});
  window.WebSocket = class {
    static OPEN = 1;
    constructor() { socket = this; this.readyState = 1; this.bufferedAmount = 0; }
    send(json) { sent.push(json); }
    close() { this.readyState = 3; }
  };
  function sample(size, seed) {
    const bytes = new Uint8Array(size);
    let expected = '';
    for (let i = 0; i < size; ++i) {
      seed = Math.imul(seed, 1664525) + 1013904223;
      bytes[i] = seed >>> 24;
      expected += String.fromCharCode(bytes[i]);
    }
    return {bytes, expected: btoa(expected)};
  }

  async function run() {
    const native = typeof Uint8Array.prototype.toBase64 === 'function';
    $('connect').click();
    socket.onopen();
    check(sent.length === 1, 'missing start');
    sent.length = 0;
    $('use-envelope').checked = true;
    const results = {};
    for (const [kind, spec] of Object.entries(settings.cases)) {
      const {bytes, operations} = spec;
      const samples = [sample(bytes, 177), sample(bytes, 986)];
      const uploads = kind.startsWith('file-');
      let input;
      if (uploads) {
        input = $('file');
        Object.defineProperty(input, 'files', {configurable: true, value: [{
          size: bytes, type: 'image/png', arrayBuffer: async () => samples[which].bytes.buffer
        }]});
      }
      // Validate whole strings, both frame types and shared IDs outside each batch.
      let which = 0;
      const output = [];
      async function batch() {
        const start = performance.now();
        for (let i = 0; i < operations; ++i) {
          which = i & 1;
          if (uploads) await input.onchange();
          else output.push(window.mediaEncode(samples[which].bytes));
        }
        const elapsed = performance.now() - start;
        if (uploads) check(sent.length === 2 * operations, 'partial upload');
        for (let i = 0; i < operations; ++i) {
          if (uploads) {
            const image = JSON.parse(sent[i * 2]), end = JSON.parse(sent[i * 2 + 1]);
            check(image.type === 'envelope' && image.frame.type === 'image' && image.frame.mimeType === 'image/png'
              && end.type === 'envelope' && end.frame.type === 'turn_end'
              && image.correlationId && image.correlationId === end.correlationId && image.turnId === end.turnId,
              'wrong image or boundary');
            output.push(image.frame.data);
          }
          check(output[i] === samples[i & 1].expected, 'encoded bytes changed');
        }
        sent.length = 0;
        output.length = 0;
        return elapsed;
      }
      for (let i = 0; i < settings.warmup; ++i) await batch();
      const ms = [];
      for (let i = 0; i < settings.samples; ++i) ms.push(await batch());
      results[kind] = {ms, bytes, operations, checked: operations * (settings.warmup + settings.samples)};
    }
    return {native, results};
  }
  function done(value) {
    const result = document.createElement('pre');
    result.id = 'result';
    result.textContent = JSON.stringify(value);
    document.body.replaceChildren(result);
  }
  window.addEventListener('load', () => run().then(done, error => done({error: String(error)})));
})();
