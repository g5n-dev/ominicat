/* Headless-only fixture. The page, DOM, CSS, event handlers and layout are real.
   Requests, frame arrivals and the animation clock are controlled locally. */
(() => {
  'use strict';
  const $ = id => document.getElementById(id);
  const count = Number(new URL(location.href).searchParams.get('stages'));
  const stages = Array.from({length: count}, (_, index) => ({index, id: 'stage-' + index, type: 'echo'}));
  const runtime = {schemaVersion: 1, pipeline: {stages}, activity: {supported: true},
    runtime: {javaVersion: '17', workerBackend: 'platform'}, config: {maxSessions: 256},
    metrics: {activeSessions: 1, framesInTotal: 0, framesOutTotal: 0}, memory: {heapUsedBytes: 1048576}};
  let cursor = 0, socket, received = 0, reads = 0, updates = 0;
  const events = [];
  function record(task, phase, frame, stage, preview = 'synthetic') {
    const seq = ++cursor;
    events.push({seq, sessionId: 's', runId: 's:correlation:' + task, correlationId: String(task),
      clientSessionId: 'c', timeNanos: String(seq * 1000), phase, frameType: 'text', preview,
      outcome: 'observed', frameId: task + '-' + frame, causationId: '',
      invocationId: stage ? task + ':call:' + stage.index : '',
      stageIndex: stage?.index ?? -1, stageId: stage?.id ?? 'transport', stageType: stage?.type ?? 'transport'});
  }
  for (let task = 0; task < 6; task++) {
    record(task, 'ingress_accepted', 0);
    if (task < 2) continue;
    for (const stage of stages) {
      record(task, 'enter', stage.index, stage);
      record(task, 'output', stage.index + 1, stage);
    }
    record(task, 'transport_output_written', stages.length);
  }
  window.requestAnimationFrame = () => 1;
  window.WebSocket = class {
    static OPEN = 1;
    constructor() { socket = this; this.readyState = 1; this.bufferedAmount = 0; }
    send() {}
    close() { this.readyState = 3; }
  };
  window.fetch = async url => {
    let payload;
    if (url === '/api/runtime') {
      runtime.metrics.framesInTotal++;
      payload = runtime;
    } else {
      const after = Number(new URL(url, location.href).searchParams.get('after'));
      const page = events.slice(after, after + 128);
      const next = after + page.length;
      payload = {schemaVersion: 1, streamId: 'board', oldestSeq: 1, latestSeq: cursor,
        nextCursor: next, lost: 0, gap: false, reset: false, incomplete: false, events: page};
      reads++;
    }
    const body = JSON.stringify(payload);
    return {ok: true, status: 200, json: async () => JSON.parse(body)};
  };
  const check = (ok, label) => { if (!ok) throw new Error(label); };
  const settle = async () => { for (let index = 0; index < 6; index++) await Promise.resolve(); };
  const cards = () => document.querySelectorAll('.execution-card');
  const paths = () => [...$('task-paths').children].map(path => path.getAttribute('d'));
  function layout() {
    check($('scene-world').getBoundingClientRect().width > 0, 'no layout');
  }
  async function operation(kind) {
    if (kind === 'frame') {
      socket.onmessage({data: JSON.stringify({type: 'text', text: 'incoming ' + ++received})});
    } else if (kind === 'metadata') {
      $('refresh-runtime').click();
    } else {
      if (kind === 'append') record(5, 'ingress_accepted', 'extra-' + ++updates, null, 'update ' + updates);
      $('activity-refresh').click();
    }
    await settle();
    layout();
  }
  async function run() {
    await settle();
    for (let i = 128; i < cursor; i += 128) await operation('idle');
    $('connect').click();
    socket.onopen();
    await settle();
    check(cards().length === 4 * count && $('task-total').textContent === '6', 'incomplete board');
    check($('task-produced').textContent === '4' && paths().length > 0, 'missing output or path');
    const lane = document.querySelector('.input-lane .lane-cards');
    lane.scrollTop = 30;
    lane.dispatchEvent(new Event('scroll'));
    const offset = lane.scrollTop;
    check(offset > 0, 'scroll fixture');
    check(!matchMedia('(prefers-reduced-motion: reduce)').matches, 'unexpected forced motion preference');
    for (const control of ['overview-motion', 'motion']) {
      $(control).click();
      check(getComputedStyle(cards()[0]).animationPlayState === 'paused'
        && $('overview-motion').getAttribute('aria-pressed') === 'false'
        && $('motion').getAttribute('aria-pressed') === 'false', 'motion pause');
      $(control).click();
      check(getComputedStyle(cards()[0]).animationPlayState === 'running', 'motion resume');
    }
    const results = {};
    for (const kind of ['idle', 'metadata', 'frame', 'append']) {
      cards()[0].click();
      for (let i = 0; i < 16; i++) await operation(kind);
      const before = [reads, runtime.metrics.framesInTotal, received, updates];
      const operations = kind === 'idle' ? 200 : 12;
      const ms = [];
      for (let sample = 0; sample < 5; sample++) {
        const start = performance.now();
        for (let i = 0; i < operations; i++) await operation(kind);
        ms.push(performance.now() - start);
      }
      const deltas = [reads, runtime.metrics.framesInTotal, received, updates].map((n, i) => n - before[i]);
      const expected = {idle: [1000,0,0,0], metadata: [0,60,0,0], frame: [0,0,60,0], append: [60,0,0,60]};
      check(String(deltas) === String(expected[kind]), 'missing updates ' + kind);
      const card = cards()[0], identity = $('task-detail').querySelector('.task-identity');
      identity.open = true;
      identity.querySelector('summary').focus({preventScroll: true});
      const links = paths();
      // Count inserted elements on a separate exchange, outside the timer.
      let inserted = 0;
      const countNodes = records => {
        for (const record of records) for (const node of record.addedNodes) {
          if (node.nodeType === 1) inserted += 1 + node.querySelectorAll('*').length;
        }
      };
      const counter = new MutationObserver(countNodes);
      for (const node of [...document.querySelectorAll('.lane-cards'), $('task-paths'), $('task-detail')]) {
        counter.observe(node, {childList: true, subtree: true});
      }
      await operation(kind);
      countNodes(counter.takeRecords());
      counter.disconnect();
      const detail = $('task-detail').querySelector('.task-identity');
      check(detail.open && detail.querySelector('summary') === document.activeElement, 'lost detail focus');
      check(lane.scrollTop === offset && paths().length === links.length && links.every((d,i) => d === paths()[i]), 'scroll or links');
      check(cards().length === 4 * count && $('task-total').textContent === '6', 'lost task');
      if (kind === 'frame') check($('received-total').textContent === received + ' frames', 'frame counter');
      if (kind === 'append') {
        const rows = $('task-detail').querySelector('.task-event-list').children;
        check(lane.textContent.includes('update ' + updates) && rows.length === 64
          && rows[63].textContent.includes('update ' + updates) && rows[0].textContent.includes('#' + (cursor - 63) + ' ·'), 'stale append');
      }
      results[kind] = {ms, inserted, sameCard: card === cards()[0], sameDetail: detail === identity};
      $('overview-close').click();
      results[kind].returnedFocus = document.activeElement === cards()[0];
    }
    return results;
  }
  function done(value) {
    const result = document.createElement('pre');
    result.id = 'result';
    result.textContent = JSON.stringify(value);
    document.body.replaceChildren(result);
  }
  window.addEventListener('load', () => run().then(done, error => done({error: String(error)})));
})();
