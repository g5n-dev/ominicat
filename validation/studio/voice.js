// Synthetic browser capture through the page's actual worklet, transport and player.
// Install the private stream before touching any Studio control. Nothing is audible.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const clock = () => performance.now();
  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
  const query = new URLSearchParams(location.search);
  const chunks = query.has('chunks'), finish = query.get('finish');
  const packetSamples = 24 * Number(query.get('packet') || 20);
  let player = null;
  const records = [];
  let source, stream, active, finished = false, expected = 0;
  const warmup = 2, samples = 2;
  function check(value, reason) { if (!value) throw Error(reason); }
  function report(value) {
    if (finished) return;
    finished = true;
    const output = document.createElement('pre');
    output.id = 'voice-result';
    output.textContent = JSON.stringify(value);
    document.body.append(output);
    fetch($('waiting').src.replace('/wait', '/done'), {mode: 'no-cors'});
  }
  const fail = error => report({error: String(error.message || error).slice(0, 100)});
  window.addEventListener('error', event => fail(event.error || event.message));
  window.addEventListener('unhandledrejection', event => fail(event.reason));
  async function until(condition, timeout = 4000) {
    const deadline = clock() + timeout;
    while (!condition()) {
      check(clock() < deadline, 'missing browser event');
      await pause(10);
    }
  }
  Object.defineProperty(navigator.mediaDevices, 'getUserMedia', {value: async () => {
    check(!stream, 'multiple microphone acquisitions');
    source = new AudioContext();
    const constant = source.createConstantSource();
    constant.offset.value = 0.25;
    const input = source.createMediaStreamDestination();
    constant.connect(input);
    constant.start();
    await source.resume();
    stream = input.stream;
    return stream;
  }});
  if (finish) {
    const stop = AudioBufferSourceNode.prototype.stop;
    AudioBufferSourceNode.prototype.stop = function(...args) {
      fail('scheduled PCM was stopped before its ended event');
      return stop.apply(this, args);
    };
  }
  const start = AudioBufferSourceNode.prototype.start;
  AudioBufferSourceNode.prototype.start = function(when, ...rest) {
    const result = start.call(this, when, ...rest);
    const r = active, buffer = this.buffer, values = buffer.getChannelData(0);
    check(buffer.numberOfChannels === 1 && buffer.sampleRate === 24000, 'playback format');
    if (!r.buffers++) {
      player = this.context;
      r.firstMs = clock() - r.start;
      r.plannedMs = r.firstMs + Math.max(0, when - this.context.currentTime) * 1000;
    }
    else r.gapMs += Math.max(0, when - r.next) * 1000;
    r.next = when + buffer.duration;
    for (const value of values) {
      const sample = ((r.played++ * 37 + r.turn * 41) % 509) - 254;
      check(sample / 32768 === value, 'playback sample mismatch');
    }
    this.addEventListener('ended', () => {
      if (finish && this.context.currentTime + 0.01 < when + buffer.duration) fail('early source end');
      r.ended += values.length;
      r.endedMs = clock() - r.start;
    }, {once: true});
    return result;
  };
  async function exercise() {
    for (let turn = 0; turn < warmup + samples; turn++) {
      const count = turn < warmup ? 2400 : 120000;
      const r = active = {turn, buffers: 0, played: 0, ended: 0, gapMs: 0, frames: 0,
        bytes: 0, reads: 0, boundaries: 0, text: '', count};
      $('record').click();
      await until(() => $('record').classList.contains('recording')
        && parseFloat($('capture-level').style.width) > 10);
      await pause(240);
      r.start = clock();
      $('record').click();
      check(r.upload && stream.getTracks().every(track => track.readyState === 'ended'), 'capture release');
      const finalTurn = finish && turn === warmup + samples - 1;
      if (finalTurn && finish === 'upload') $('finish').click();
      await source.close();
      stream = null;
      if (finalTurn && finish === 'playing') {
        await until(() => r.firstMs > 0);
        $('finish').click();
      }
      await until(() => r.boundaries === 2 && r.ended === count && r.feedMs > 0, 16000);
      check(r.played === count && r.bytes === count * 2 && r.text === 'turn ' + turn, 'turn content');
      check(r.frames === (chunks ? count / packetSamples : 1), 'PCM frames');
      records.push(r);
    }
    if (!finish) return $('finish').click();
    await until(() => player.state === 'closed' && active.closeMs > 0);
    check(active.endReceived && active.closeMs < active.endedMs, 'socket did not close during playback');
    report({chunks, records});
  }
  window.WebSocket = class extends WebSocket {
    send(json) {
      const wire = JSON.parse(json), frame = wire.frame || wire;
      if (frame.type === 'audio') {
        check(frame.sampleRate === 16000 && frame.channels === 1 && !active.upload, 'microphone format');
        active.upload = frame.data;
      }
      super.send(json);
      if (frame.type === 'turn_end') active.sentMs = clock() - active.start;
    }
    constructor(...args) {
      super(...args);
      this.addEventListener('message', event => {
        const wire = JSON.parse(event.data), frame = wire.frame || wire;
        if (frame.type === 'start') { setTimeout(() => exercise().catch(fail), 0); return; }
        if (frame.type === 'end') { active.endReceived = true; return; }
        check(wire.type === 'envelope', 'expected envelope');
        if (frame.type === 'text') {
          if (!active.text) active.textMs = clock() - active.start;
          active.text += frame.text;
        }
        else if (frame.type === 'audio') {
          if (!active.frames) active.audioMs = clock() - active.start;
          const size = atob(frame.data).length;
          check(frame.channels === 1 && frame.sampleRate === 24000, 'wire format');
          if (chunks) {
            check(size === packetSamples * 2 && frame.startSample === expected && frame.streamId === 'speech', 'position');
            expected += size / 2;
          }
          active.bytes += size;
          active.frames++;
        } else if (frame.type === 'turn_end') {
          active.boundaries++;
          active.wireMs = clock() - active.start;
        } else throw Error('unexpected frame ' + frame.type);
      });
      // Install after Studio attaches its message handler, so the next
      // frame measures the committed log after any queued scroll callback.
      this.addEventListener('open', () => this.addEventListener('message', () => {
        const r = active;
        if (r?.boundaries !== 2 || r.handledMs !== undefined) return;
        r.handledMs = clock() - r.start;
        requestAnimationFrame(() => {
          const feed = $('feed');
          check(feed.clientHeight > 0 && feed.children.length <= 80, 'visible log');
          check(Math.abs(scrollHeight.call(feed) - feed.clientHeight - feed.scrollTop) <= 1, 'missing tail');
          r.feedMs = clock() - r.start;
        });
      }));
      this.addEventListener('close', event => {
        if (finish) {
          check(event.wasClean && event.code === 1000 && active.turn === warmup + samples - 1,
            'unclean or premature close ' + event.code);
          active.closeMs = clock() - active.start;
          return;
        }
        check(event.code === 1000 && records.length === warmup + samples, 'premature close ' + event.code);
        report({chunks, records});
      });
    }
  };
  const scrollHeight = Object.getOwnPropertyDescriptor(Element.prototype, 'scrollHeight').get;
  document.addEventListener('DOMContentLoaded', () => {
    Object.defineProperty($('feed'), 'scrollHeight', {get() {
      if (active?.start && !active.feedMs) active.reads++;
      return scrollHeight.call(this);
    }});
    $('debug-tab').click();
    document.querySelector('[data-mode="audio"]').click();
    $('use-envelope').checked = true;
    $('connect').click();
  });
})();
