// Temporary Chromium overlay. Keep native WebSocket traffic and the real
// monotonic clock. In the delayed case deliver only the close event to Studio
// after its ACK deadline and before the intentionally postponed timer task.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const late = location.search === '?late';
  const sent = [[], []], closed = [];
  let attempts = 0, alarms = 0, held = 0, started = 0, elapsed = 0, timeout = false;

  function finish() {
    const node = document.createElement('pre');
    node.id = 'waits-result';
    node.textContent = JSON.stringify({sent, closed, alarms, held, timeout, elapsed});
    document.body.append(node);
    fetch($('waiting').src.replace('/wait', '/done'), {mode: 'no-cors'});
  }

  function controls() {
    const schedule = window.setTimeout;
    window.setTimeout = function(callback, delay, ...args) {
      if ((delay >= 14000 && delay <= 15000) || delay >= 110000) {
        alarms++;
        if (late) delay += 12000;
      }
      return schedule(callback, delay, ...args);
    };
    try {
      started = performance.now();
      $('interrupt').click();
      $('finish').click();
    } finally { window.setTimeout = schedule; }
  }

  window.WebSocket = class extends WebSocket {
    send(data) {
      const type = JSON.parse(data).type;
      sent[this.index].push(type);
      if (late && !this.index && type === 'end') {
        setTimeout(() => super.send(data), 15200);
      } else super.send(data);
    }
    constructor(...args) {
      super(...args);
      this.index = attempts++;
      this.addEventListener('message', event => {
        const type = JSON.parse(event.data).type;
        if (type === 'start') {
          if (!this.index) controls();
          else $('finish').click();
        } else if (!this.index && late && (type === 'interrupt' || type === 'end')) {
          held++;
          event.stopImmediatePropagation();
        }
      });
      this.addEventListener('close', event => {
        closed.push(event.code);
        if (!this.index) elapsed = performance.now() - started;
        setTimeout(() => {
          if (this.index) { finish(); return; }
          timeout = $('status').textContent.includes('中断确认超时');
          $('connect').click();
        }, 0);
      });
    }
  };
  document.addEventListener('DOMContentLoaded', () => {
    $('debug-tab').click();
    $('use-envelope').checked = false;
    $('connect').click();
  });
})();
