// Measure Studio's receive path after JSON parsing. A deterministic audio
// clock retains the Float32 planes for sample checks outside the timed batch.
(() => {
  'use strict';
  const settings = window.mediaSettings;
  const rate = 24000;
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const sources = [];
  let clock = 0;
  window.requestAnimationFrame = () => 1;
  window.fetch = async () => ({ok: false, status: 503});
  window.AudioContext = class {
    state = 'running';
    get currentTime() { return clock; }
    createBuffer(channels, length, sampleRate) {
      const data = Array.from({length: channels}, () => new Float32Array(length));
      return {length, sampleRate, data, getChannelData: index => data[index]};
    }
    createBufferSource() {
      return {connect() {}, disconnect() {}, start(time) { this.time = time; sources.push(this); }};
    }
  };

  function sample(i) { return ((i * 7919) & 65535) - 32768; }

  function frame(first, count, channels) {
    const bytes = new Uint8Array(count * channels * 2);
    const view = new DataView(bytes.buffer);
    for (let i = 0; i < count * channels; i++) view.setInt16(i * 2, sample(first * channels + i), true);
    let text = '';
    for (let i = 0; i < bytes.length; i += 16384) text += String.fromCharCode(...bytes.subarray(i, i + 16384));
    return {type: 'audio', data: btoa(text), sampleRate: rate, channels, streamId: 'pcm', startSample: first};
  }

  function measure(spec) {
    const {channels, samples, packets, operations} = spec;
    const frames = Array.from({length: packets}, (_, i) => frame(i * samples, samples, channels));
    function batch() {
      const start = performance.now();
      for (let n = 0; n < operations; n++) {
        const offset = sources.length;
        for (const input of frames) window.mediaPlay(input);
        window.mediaBoundary();
        for (let j = offset; j < sources.length; j++) sources[j].onended();
        const last = sources.at(-1);
        clock = last.time + last.buffer.length / rate;
      }
      const elapsed = performance.now() - start;
      let count = 0;
      for (const {buffer} of sources) {
        check(buffer.data.length === channels && buffer.sampleRate === rate, 'wrong audio format');
        for (let i = 0; i < buffer.length; i++, count++) {
          const base = (count % (samples * packets)) * channels;
          for (let c = 0; c < channels; c++) {
            check(buffer.data[c][i] === sample(base + c) / 32768, 'corrupt PCM');
          }
        }
      }
      sources.length = 0;
      check(count === samples * packets * operations, 'missing samples');
      return elapsed;
    }
    for (let n = 0; n < settings.warmup; n++) batch();
    const ms = Array.from({length: settings.samples}, batch);
    return {...spec, ms, checked: operations * (settings.warmup + settings.samples)};
  }

  window.addEventListener('load', () => {
    const pre = document.createElement('pre');
    pre.id = 'result';
    try {
      const native = typeof Uint8Array.fromBase64 === 'function';
      const results = {};
      for (const [name, spec] of Object.entries(settings.cases)) {
        const original = Uint8Array.fromBase64;
        try {
          if (spec.fallback) Uint8Array.fromBase64 = undefined;
          results[name] = measure(spec);
        } finally { Uint8Array.fromBase64 = original; }
      }
      pre.textContent = JSON.stringify({native, results});
    } catch (error) {
      pre.textContent = JSON.stringify({error: String(error)});
    }
    document.body.replaceChildren(pre);
  });
})();
