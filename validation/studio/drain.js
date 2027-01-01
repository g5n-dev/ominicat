// The first text request is held by a synthetic SSE peer. Use the real
// browser clock, release the only server slot and reconnect without replay.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const sent = [[], []];
  let attempts = 0, started, elapsed;
  function finish(result) {
    const node = document.createElement('pre');
    node.id = 'drain-result';
    node.textContent = JSON.stringify(result);
    document.body.append(node);
    fetch($('waiting').src.replace('/wait', '/done'), {mode: 'no-cors'});
  }
  async function reconnect() {
    for (let i = 0; i < 100; i++) {
      const {metrics} = await (await fetch('/api/runtime')).json();
      if (metrics.sessionsTotal === 1 && metrics.framesInTotal === 4 && !metrics.failuresTotal
          && !metrics.rejectedTotal && !metrics.admittedSessions && !metrics.activeSessions
          && !metrics.pipelineWorkers && !metrics.pendingOutputBytes) {
        $('connect').click();
        return;
      }
      await new Promise(resolve => setTimeout(resolve, 30));
    }
    finish({error: 'old session still held'});
  }
  window.WebSocket = class extends WebSocket {
    send(data) {
      const type = JSON.parse(data).type;
      sent[this.attempt].push(type);
      if (type === 'end' && !this.attempt) started = performance.now();
      super.send(data);
    }
    constructor(...args) {
      super(...args);
      this.attempt = attempts++;
      this.addEventListener('message', event => {
        if (JSON.parse(event.data).type !== 'start') return;
        if (!this.attempt) {
          $('message').value = 'hold';
          $('compose').requestSubmit();
        }
        $('finish').click();
      });
      this.addEventListener('close', event => {
        if (event.code !== 1000) { finish({error: 'unexpected close ' + event.code}); return; }
        if (this.attempt) { finish({sent, elapsed}); return; }
        elapsed = performance.now() - started;
        if (!$('status').textContent.includes('排空超时')) { finish({error: 'missing timeout'}); return; }
        reconnect().catch(() => finish({error: 'reconnect failed'}));
      });
    }
  };
  document.addEventListener('DOMContentLoaded', () => {
    $('debug-tab').click();
    $('use-envelope').checked = false;
    $('connect').click();
  });
})();
