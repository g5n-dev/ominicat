// Loaded before the unmodified console source in a temporary echo-server overlay.
// Run the actual button handler with one old frame at the browser, before Studio
// processes that message. The peer and all control replies use real WebSockets.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const envelope = location.search === '?envelope';
  const result = {envelope, audio: 0, acknowledgments: 0, scheduled: []};
  const original = AudioBufferSourceNode.prototype.start;
  AudioBufferSourceNode.prototype.start = function(...args) {
    const value = original.apply(this, args);
    result.scheduled.push(this.buffer.getChannelData(0)[0]);
    return value;
  };
  function report() {
    const output = document.createElement('pre');
    output.id = 'interrupt-result';
    output.textContent = JSON.stringify(result);
    document.body.append(output);
    fetch($('waiting').src.replace('/wait', '/done'), {mode: 'no-cors'});
  }
  function pcm(sample) {
    const bytes = new Uint8Array(320);
    for (let i = 1; i < bytes.length; i += 2) bytes[i] = sample;
    return JSON.stringify({type: 'audio', channels: 1, sampleRate: 16000,
      streamId: 'synthetic', startSample: 0, data: btoa(String.fromCharCode(...bytes))});
  }
  window.WebSocket = class extends WebSocket {
    constructor(...args) {
      super(...args);
      this.addEventListener('message', event => {
        const wire = JSON.parse(event.data), frame = wire.frame || wire;
        if (frame.type === 'start') this.send(pcm(32));
        if (frame.type === 'audio') {
          if (++result.audio === 1) {
            $('interrupt').click();
            $('interrupt').click();
          } else setTimeout(report, 150);
        }
        if (frame.type === 'interrupt' && (wire.type === 'envelope') === envelope
          && ++result.acknowledgments === 2) this.send(pcm(192));
      });
    }
  };
  document.addEventListener('DOMContentLoaded', () => {
    $('debug-tab').click();
    $('use-envelope').checked = envelope;
    $('connect').click();
  });
})();
