// Keep the socket real. Model earlier queued traffic with an offset on its
// native bufferedAmount and measure changes from actual browser send calls.
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const text = '合计 € 😀', utf8 = new TextEncoder();
  const size = frame => utf8.encode(JSON.stringify(frame)).byteLength;
  const payload = size({type: 'text', text}), boundary = size({type: 'turn_end'});
  const shortage = location.search === '?short' ? 1 : 0;
  const result = {shortage, sent: [], payload, boundary};
  window.WebSocket = class extends WebSocket {
    get bufferedAmount() { return super.bufferedAmount + (this.offset || 0); }
    send(json) {
      super.send(json);
      result.sent.push(JSON.parse(json).type);
    }
    constructor(...args) {
      super(...args);
      this.addEventListener('message', event => {
        if (JSON.parse(event.data).type !== 'start') return;
        const initial = super.bufferedAmount;
        this.offset = 2097152 - initial - payload - boundary + shortage;
        $('message').value = text;
        $('compose').requestSubmit();
        result.nativeDelta = super.bufferedAmount - initial;
        result.retained = $('message').value === text;
        const output = document.createElement('pre');
        output.id = 'turn-result';
        output.textContent = JSON.stringify(result);
        document.body.append(output);
        fetch($('waiting').src.replace('/wait', '/done'), {mode: 'no-cors'});
      });
    }
  };
  document.addEventListener('DOMContentLoaded', () => {
    $('debug-tab').click();
    $('use-envelope').checked = false;
    $('connect').click();
  });
})();
