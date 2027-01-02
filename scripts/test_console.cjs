'use strict';

// Browser-platform fakes drive the shipped page through its real DOM handlers.
// No browser, microphone, network, third-party DOM package or production test API.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const {randomUUID} = require('node:crypto');

const web = path.join(__dirname, '../ominicat-server/src/main/resources/web');
const deferred = () => {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return {promise, resolve, reject};
};
const settle = () => new Promise(resolve => setImmediate(resolve));

class Events {
  constructor() { this.listeners = new Map(); }
  addEventListener(type, callback) {
    const list = this.listeners.get(type) || [];
    list.push(callback); this.listeners.set(type, list);
  }
  removeEventListener(type, callback) {
    this.listeners.set(type, (this.listeners.get(type) || []).filter(item => item !== callback));
  }
  emit(type, properties = {}) {
    const event = {type, target: this, currentTarget: this, preventDefault() { this.defaultPrevented = true; },
      stopPropagation() { this.propagationStopped = true; }, ...properties};
    const callbacks = [...(this.listeners.get(type) || [])];
    if (typeof this['on' + type] === 'function') callbacks.push(this['on' + type]);
    return Promise.all(callbacks.map(callback => callback.call(this, event)));
  }
  dispatchEvent(event) { return this.emit(event.type, event); }
}

class Element extends Events {
  constructor(tag, owner) {
    super(); this.tagName = tag.toUpperCase(); this.ownerDocument = owner;
    this.children = []; this.attributes = {}; this.dataset = {}; this.style = {setProperty(name, value) { this[name] = value; }};
    this.classes = new Set(); this.classList = {
      add: (...items) => items.forEach(item => this.classes.add(item)),
      remove: (...items) => items.forEach(item => this.classes.delete(item)),
      contains: item => this.classes.has(item),
      toggle: (item, force) => { const add = force === undefined ? !this.classes.has(item) : force; add ? this.classes.add(item) : this.classes.delete(item); return add; },
    };
    this.value = ''; this.files = []; this.disabled = false; this.hidden = false; this.checked = false;
    this.clientWidth = 1000; this.clientHeight = 480; this.scrollTop = 0;
  }
  get id() { return this.attributes.id || ''; }
  set id(value) { this.setAttribute('id', value); }
  get className() { return [...this.classes].join(' '); }
  set className(value) { this.classes = new Set(String(value).split(/\s+/).filter(Boolean)); }
  get textContent() { return (this.text || '') + this.children.map(child => child.textContent).join(''); }
  set textContent(value) { this.replaceChildren(); this.text = String(value); }
  get hidden() { return this._hidden || false; }
  set hidden(value) { this._hidden = !!value; if (value) this.attributes.hidden = ''; else delete this.attributes.hidden; }
  get firstChild() { return this.children[0] || null; }
  get lastChild() { return this.children.at(-1) || null; }
  get childElementCount() { return this.children.length; }
  get scrollHeight() { return this.children.length * 24; }
  setAttribute(name, value) {
    this.attributes[name] = String(value);
    if (name === 'class') this.className = value;
    if (name === 'id') this.ownerDocument.ids.set(String(value), this);
    if (name.startsWith('data-')) this.dataset[name.slice(5).replace(/-([a-z])/g, (_, letter) => letter.toUpperCase())] = String(value);
    if (name === 'disabled') this.disabled = true;
    if (name === 'hidden') this.hidden = true;
    if (name === 'checked') this.checked = true;
    if (name === 'value') this.value = String(value);
  }
  getAttribute(name) { return this.attributes[name] ?? null; }
  removeAttribute(name) { delete this.attributes[name]; if (name === 'disabled') this.disabled = false; if (name === 'hidden') this.hidden = false; }
  hasAttribute(name) { return this.getAttribute(name) !== null; }
  toggleAttribute(name, force) { const enabled = force === undefined ? !this.hasAttribute(name) : force; if (enabled) this.setAttribute(name, ''); else this.removeAttribute(name); return enabled; }
  append(...items) {
    for (let child of items) {
      if (!(child instanceof Element)) { const text = new Element('text', this.ownerDocument); text.text = String(child); child = text; }
      if (child.tagName === 'FRAGMENT') { this.append(...child.children.slice()); continue; }
      child.remove(); child.parentElement = this; this.children.push(child);
    }
  }
  appendChild(child) { this.append(child); return child; }
  prepend(...items) { const previous = this.children.slice(); this.replaceChildren(...items, ...previous); }
  replaceChildren(...items) { for (const child of this.children) child.parentElement = null; this.children = []; this.text = ''; this.append(...items); }
  remove() { if (this.parentElement) { this.parentElement.children = this.parentElement.children.filter(child => child !== this); this.parentElement = null; } }
  matches(selector) {
    selector = selector.trim();
    if (selector.startsWith('#')) return this.id === selector.slice(1);
    if (selector.startsWith('.')) return this.classes.has(selector.slice(1));
    const attribute = selector.match(/^\[([^=\]]+)(?:=["']?([^"'\]]+)["']?)?\]$/);
    if (attribute) return this.getAttribute(attribute[1]) !== null && (attribute[2] === undefined || this.getAttribute(attribute[1]) === attribute[2]);
    return this.tagName.toLowerCase() === selector.toLowerCase();
  }
  querySelectorAll(selector) {
    const result = []; const selectors = selector.split(',');
    const visit = node => { for (const child of node.children) { if (selectors.some(item => child.matches(item))) result.push(child); visit(child); } };
    visit(this); return result;
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
  closest(selector) { for (let node = this; node; node = node.parentElement) if (node.matches(selector)) return node; return null; }
  set innerHTML(markup) { this.replaceChildren(); parseMarkup(String(markup), this, this.ownerDocument); }
  get innerHTML() { return this.textContent; }
  getBoundingClientRect() {
    if (this.ownerDocument.measureElement) return this.ownerDocument.measureElement(this);
    return {left: 0, top: 0, x: 0, y: 0, width: this.clientWidth, height: this.clientHeight, right: this.clientWidth, bottom: this.clientHeight};
  }
  getBBox() { return this.getBoundingClientRect(); }
  getTotalLength() { return 1000; }
  getPointAtLength(length) { return {x: length, y: 100}; }
  getContext() { return new Proxy({}, {get: (_, key) => key === 'measureText' ? text => ({width: text.length * 8}) : () => {}}); }
  focus() { this.ownerDocument.activeElement = this; }
  setPointerCapture(id) { (this.pointerCaptures ||= new Set()).add(id); }
  hasPointerCapture(id) { return this.pointerCaptures?.has(id) || false; }
  releasePointerCapture(id) { this.pointerCaptures?.delete(id); }
  scrollIntoView() {}
  requestSubmit() { return this.emit('submit'); }
  showModal() { this.open = true; }
  close() { this.open = false; }
  click() { return this.disabled ? Promise.resolve() : this.emit('click'); }
}

function parseMarkup(html, root, document) {
  const stack = [root];
  const cleaned = html.replace(/<(style|script)\b[^>]*>[\s\S]*?<\/\1>/gi, '');
  for (const match of cleaned.matchAll(/<\/?([\w-]+)\b([^>]*)>|([^<]+)/g)) {
    if (!match[1]) { stack.at(-1).text = (stack.at(-1).text || '') + match[3]; continue; }
    const tag = match[1].toLowerCase();
    if (match[0].startsWith('</')) { if (stack.length > 1) stack.pop(); continue; }
    const node = new Element(tag, document);
    for (const attribute of match[2].matchAll(/([^\s=\/]+)(?:=(?:"([^"]*)"|'([^']*)'|([^\s]+)))?/g))
      node.setAttribute(attribute[1], attribute[2] ?? attribute[3] ?? attribute[4] ?? '');
    stack.at(-1).append(node);
    if (!['input', 'meta', 'link', 'br', 'hr', 'img', 'path', 'circle', 'line'].includes(tag) && !match[0].endsWith('/>')) stack.push(node);
  }
}

function makeDocument(html) {
  const document = new Events(); document.ids = new Map();
  document.body = new Element('body', document); document.documentElement = new Element('html', document);
  document.hidden = false; document.visibilityState = 'visible'; document.readyState = 'complete';
  document.createElement = tag => new Element(tag, document);
  document.createElementNS = (_, tag) => new Element(tag, document);
  document.createDocumentFragment = () => new Element('fragment', document);
  document.createTextNode = text => { const node = new Element('text', document); node.text = text; return node; };
  document.getElementById = id => document.ids.get(id) || null;
  document.querySelectorAll = selector => document.body.querySelectorAll(selector);
  document.querySelector = selector => document.body.querySelector(selector);
  parseMarkup(html, document.body, document);
  const parsedRoot = document.body.querySelector('html');
  const parsedBody = document.body.querySelector('body');
  if (parsedRoot) document.documentElement = parsedRoot;
  if (parsedBody) document.body = parsedBody;
  return document;
}

function clock() {
  let next = 1; const timers = new Map(), frames = new Map(), intervals = new Set(), errors = [];
  const result = {now: 0, timers, frames, errors};
  result.setTimeout = (callback, delay = 0) => { const id = next++; timers.set(id, {callback, at: result.now + Number(delay)}); return id; };
  result.clearTimeout = id => { timers.delete(id); intervals.delete(id); };
  result.requestAnimationFrame = callback => { const id = next++; frames.set(id, callback); return id; };
  result.cancelAnimationFrame = id => frames.delete(id);
  result.setInterval = (callback, delay) => {
    const id = next++; intervals.add(id); const run = () => { callback(); if (intervals.has(id)) timers.set(id, {callback: run, at: result.now + delay}); };
    timers.set(id, {callback: run, at: result.now + delay}); return id;
  };
  result.tick = async milliseconds => {
    const end = result.now + milliseconds; let runs = 0;
    while (true) {
      const entry = [...timers].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
      if (!entry) break;
      assert.ok(++runs < 1000, 'unbounded timer scheduling');
      const [id, timer] = entry; timers.delete(id); result.now = timer.at;
      Promise.resolve(timer.callback()).catch(error => errors.push(error)); await settle();
    }
    result.now = end; await settle();
  };
  return result;
}

const runtime = () => ({schemaVersion: 1, status: 'running', pipeline: {editable: false, nodeTracing: false,
  stages: [{id: 'stage-0', index: 0, type: 'echo'}]}, security: {bearerRequired: false},
  config: {queueCapacity: 256, maxSessions: 256, maxConnections: 512, maxFrameBytes: 1048576, idleTimeoutSeconds: 60, maxPendingOutputBytes: 4194304},
  runtime: {javaVersion: '17.0.21', workerBackend: 'platform', uptimeMillis: 1000, availableProcessors: 4},
  metrics: {connections: 1, activeSessions: 1, admittedSessions: 1, pipelineWorkers: 1, pendingOutputBytes: 0,
    sessionsTotal: 1, framesInTotal: 0, framesOutTotal: 0, rejectedTotal: 0, failuresTotal: 0, bytesOutTotal: 0},
  memory: {heapUsedBytes: 1048576, heapCommittedBytes: 16777216, heapMaxBytes: 268435456, nonHeapUsedBytes: 1048576,
    directUsedBytes: 0, directCapacityBytes: 0, directBufferCount: 0}, threads: {scope: 'platform', live: 8, daemon: 6, peak: 8}});

async function harness(options = {}) {
  const time = clock(), document = makeDocument(fs.readFileSync(path.join(web, 'index.html'), 'utf8'));
  const sockets = [], contexts = [], worklets = [], captures = [], modules = [], fetches = [];
  class Socket extends Events {
    static CONNECTING = 0; static OPEN = 1; static CLOSING = 2; static CLOSED = 3;
    constructor(url, protocols) { super(); this.url = url; this.protocols = protocols; this.readyState = 0; this.sent = []; this.bufferedAmount = 0; sockets.push(this); }
    open() { this.readyState = 1; return this.emit('open'); }
    send(value) { assert.equal(this.readyState, 1); this.sent.push(JSON.parse(value)); }
    close(code = 1000, wasClean = true) { if (this.readyState === 3) return; this.readyState = 3; return this.emit('close', {code, wasClean, reason: ''}); }
    message(value) { return this.emit('message', {data: typeof value === 'string' ? value : JSON.stringify(value)}); }
  }
  class AudioContext extends Events {
    constructor() { super(); this.state = options.resume ? 'suspended' : 'running'; this.sampleRate = options.captureRate ?? 48000; this.destination = {}; this.nodes = []; contexts.push(this);
      this.audioWorklet = {addModule: () => { const operation = deferred(); modules.push(operation); if (!options.delayModule) operation.resolve(); return operation.promise; }}; }
    get currentTime() { return time.now / 1000; }
    resume() { this.resumeCalls = (this.resumeCalls || 0) + 1; return options.resume?.promise ?? Promise.resolve(); }
    close() { this.state = 'closed'; return Promise.resolve(); }
    node(extra = {}) { const node = {connect() {}, disconnect() { this.disconnected = true; }, ...extra}; this.nodes.push(node); return node; }
    createMediaStreamSource(stream) {
      return this.node({mediaStream: stream, connections: 0, connect() { this.connections++; }});
    }
    createGain() { return this.node({gain: {value: 1}}); }
    createBuffer(channels, length, rate) {
      const planes = Array.from({length: channels}, () => new Float32Array(length));
      return {duration: length / rate, getChannelData: channel => planes[channel]};
    }
    createBufferSource() { return this.node({start(when) { this.started = true; this.when = when; }, stop() { this.stopped = true; this.onended?.(); }}); }
  }
  class Worklet extends Events {
    constructor(context, name, config) {
      super(); this.context = context; this.config = config; this.port = new Events(); this.port.start = () => {}; this.port.postMessage = () => {}; this.port.close = () => { this.port.closed = true; }; worklets.push(this); }
    connect() {} disconnect() { this.disconnected = true; }
  }
  const media = {getUserMedia: () => { const operation = deferred(); captures.push(operation); return operation.promise; }};
  function stream() { const track = {kind: 'audio', readyState: 'live', stop() { this.readyState = 'ended'; this.stops = (this.stops || 0) + 1; }}; return {track, get active() { return track.readyState === 'live'; }, getTracks: () => [track], getAudioTracks: () => [track]}; }
  const fetch = (url, config = {}) => {
    const operation = deferred(); const item = {url, config, operation, active: true}; fetches.push(item);
    const aborted = () => { item.active = false; item.aborted = true; const error = new Error('aborted'); error.name = 'AbortError'; operation.reject(error); };
    config.signal?.addEventListener('abort', aborted, {once: true});
    if (config.signal?.aborted) aborted();
    if (!options.delayFetch) {
      const data = String(url).startsWith('/api/activity')
        ? options.activity?.(url, item)
        : (options.runtime ? options.runtime() : runtime());
      item.active = false; operation.resolve({ok: true, status: 200, json: async () => data});
    }
    return operation.promise;
  };
  const window = new Events(), motion = new Events(); motion.matches = false; motion.addListener = callback => motion.addEventListener('change', callback);
  const storage = () => { const values = new Map(); return {values, getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, String(value)), removeItem: key => values.delete(key)}; };
  const blobs = [];
  class BrowserURL extends URL { static createObjectURL(blob) { blobs.push(blob); return 'blob:synthetic-capture'; } static revokeObjectURL() {} }
  let hash = '';
  const location = {protocol: 'http:', host: '127.0.0.1:8080', port: '8080', origin: 'http://127.0.0.1:8080',
    get href() { return this.origin + '/' + hash; }, get hash() { return hash; },
    set hash(value) { const next = String(value).startsWith('#') ? String(value) : '#' + value; if (next !== hash) { hash = next; Promise.resolve().then(() => window.emit('hashchange')); } }};
  const history = {replaceState(_, title, url) { if (url !== undefined) hash = new URL(url, location.href).hash; }};
  const sandbox = {document, navigator: {mediaDevices: media}, location, history,
    WebSocket: Socket, AudioContext, webkitAudioContext: AudioContext, AudioWorkletNode: Worklet, fetch,
    AbortController, DOMException, Blob, TextEncoder, TextDecoder, Uint8Array, Float32Array, ArrayBuffer, DataView,
    URL: BrowserURL, crypto: {randomUUID}, Event: class { constructor(type) { this.type = type; } preventDefault() {} },
    performance: {now: () => time.now}, matchMedia: () => motion, devicePixelRatio: 1, console,
    setTimeout: time.setTimeout, clearTimeout: time.clearTimeout, setInterval: time.setInterval, clearInterval: time.clearTimeout,
    requestAnimationFrame: time.requestAnimationFrame, cancelAnimationFrame: time.cancelAnimationFrame,
    atob: text => Buffer.from(text, 'base64').toString('binary'), btoa: text => Buffer.from(text, 'binary').toString('base64'),
    localStorage: storage(), sessionStorage: storage(), isSecureContext: true,
    ResizeObserver: class {observe() {} disconnect() {}}, getComputedStyle: () => ({getPropertyValue: () => '#ffffff'})};
  sandbox.window = sandbox; sandbox.self = sandbox;
  sandbox.addEventListener = window.addEventListener.bind(window); sandbox.removeEventListener = window.removeEventListener.bind(window);
  const context = vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path.join(web, 'console.js'), 'utf8'), context, {filename: 'console.js'});
  await document.emit('DOMContentLoaded'); await settle();
  return {document, time, sockets, contexts, worklets, blobs, captures, modules, fetches, stream, motion, window, sandbox,
    element(id) { const value = document.getElementById(id); assert.ok(value, 'missing public control #' + id); return value; },
    async hide() { document.hidden = true; document.visibilityState = 'hidden'; await document.emit('visibilitychange'); await settle(); },
    async dispose() { await window.emit('pagehide'); await settle(); for (const socket of sockets) await socket.close(); await settle(); assert.deepEqual(time.errors, []); }};
}

const payload = wire => wire.type === 'envelope' ? wire.frame : wire;
async function connect(h) {
  if (h.document.getElementById('debug-view')?.hidden) { await h.element('debug-tab').click(); await settle(); }
  const before = h.sockets.length;
  await h.element('connect').click(); await settle();
  assert.equal(h.sockets.length, before + 1, 'Connect must open one WebSocket');
  const socket = h.sockets.at(-1); await socket.open(); await settle();
  assert.equal(payload(socket.sent[0]).type, 'start');
  return socket;
}
async function mode(h, value) {
  const tab = h.document.querySelectorAll('[data-mode]').find(node => node.dataset.mode === value);
  assert.ok(tab, 'input tab ' + value); await tab.click(); await settle();
}
async function submit(h, text) { h.element('message').value = text; await h.element('compose').emit('submit'); await settle(); }

// Canonical ActivityJournal wire records. These are synthetic observations, not
// a second implementation of the page's projection or a simulated processor.
function activityEvent(seq, values = {}) {
  const sessionId = values.sessionId || 'ws-stream-a-1';
  const correlationId = values.correlationId ?? 'same-correlation';
  return {seq, timeNanos: String(1000000000 + seq * 1000000), sessionId,
    clientSessionId: 'browser-session', runId: correlationId ? sessionId + ':correlation:' + correlationId : '',
    correlationId, frameId: 'input-1', causationId: '', invocationId: '', stageId: 'transport', stageIndex: -1,
    stageType: 'transport', phase: 'ingress_accepted', frameType: 'text', preview: 'synthetic input', outcome: 'accepted',
    ...values};
}
function activityPage(streamId, events, values = {}) {
  const latest = events.at(-1)?.seq || 0;
  return {schemaVersion: 1, streamId, capacity: 1024, pageSize: 128, oldestSeq: latest ? 1 : 0,
    latestSeq: latest, nextCursor: latest, gap: false, lost: 0, reset: false, incomplete: false,
    events, ...values};
}
function observedRuntime() {
  const value = runtime(); value.activity = {supported: true, mode: 'connection-opt-in'};
  value.pipeline.stages.push({id: 'stage-1', index: 1, type: 'echo'}); return value;
}
async function paint(h, frames = 1) {
  for (let index = 0; index < frames; index++) {
    await h.time.tick(40);
    const callbacks = [...h.time.frames.values()]; h.time.frames.clear();
    for (const callback of callbacks) callback(h.time.now);
    await settle();
  }
}

test('local YAML draft preserves initialization, reset, write and drain deadlines and tolerates older servers', async t => {
  for (const [startup, drain, reset, write] of [[0, 0, 0, 0], [10, 90, 5, 18], [undefined, 17, 6], [10, 90], []]) {
    const h = await harness({runtime() {
      const value = runtime();
      if (startup !== undefined) value.config.initializationTimeoutSeconds = startup;
      if (reset !== undefined) value.config.resetTimeoutSeconds = reset;
      if (write !== undefined) value.config.writeTimeoutSeconds = write;
      if (drain !== undefined) value.config.drainTimeoutSeconds = drain;
      return value;
    }});
    t.after(() => h.dispose());
    await h.element('reset-config').click(); await settle();
    const yaml = h.element('config-draft').value;
    assert.match(yaml, /^idleTimeoutSeconds: 60$/m);
    for (const [name, seconds] of Object.entries({initializationTimeoutSeconds: startup, resetTimeoutSeconds: reset, drainTimeoutSeconds: drain, writeTimeoutSeconds: write})) {
      if (seconds === undefined) assert.ok(!yaml.includes(name));
      else assert.ok(yaml.includes(name + ': ' + seconds + '\n'));
    }
  }
});

const playChunk = (socket, count = 160) => socket.message({
  type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(count * 2).toString('base64')
});

test('already submitted PCM stays silent until the matching interruption reply', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  const old = h.contexts[0];
  await h.element('interrupt').click();
  const ack = socket.sent.at(-1);
  assert.equal(ack.type, 'envelope');
  assert.equal(old.state, 'closed');
  await playChunk(socket);
  assert.equal(h.contexts.length, 1, 'in-flight audio restarted playback');
  await socket.message({type: 'interrupt'});
  await socket.message({...ack, id: randomUUID()});
  await playChunk(socket);
  assert.equal(h.contexts.length, 1, 'an unrelated interrupt released audio');
  await socket.message(ack);
  await playChunk(socket);
  assert.equal(h.contexts.length, 2);
  assert.equal(h.contexts[1].nodes.length, 1);
  await h.time.tick(15001);
  assert.equal(socket.readyState, 1);
});

test('ordered raw and enveloped interrupts hold playback through the last reply', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  const acks = [];
  for (const use of [false, false, true, true, false, false]) {
    h.element('use-envelope').checked = use;
    await h.element('interrupt').click();
    acks.push(socket.sent.at(-1));
  }
  for (const ack of acks) {
    await playChunk(socket);
    assert.equal(h.contexts.length, 0, 'early admission');
    await socket.message(ack);
  }
  await playChunk(socket);
  assert.equal(h.contexts[0].nodes.length, 1);
  h.element('use-envelope').checked = false;
  await h.element('interrupt').click();
  await h.element('interrupt').click();
  await socket.message({type: 'interrupt'});
  await playChunk(socket);
  assert.equal(h.contexts.length, 1);
  await socket.message({type: 'interrupt'});
  await playChunk(socket);
  assert.equal(h.contexts.length, 2);
});

test('a missing interrupt reply expires once despite activity and a repeated interrupt', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('interrupt').click();
  const first = socket.sent.at(-1);
  await h.time.tick(14999);
  await h.element('interrupt').click();
  await socket.message(first);
  await socket.message({type: 'text', text: 'still active'});
  assert.equal(socket.readyState, 1);
  await h.time.tick(1);
  assert.equal(socket.readyState, 3);
  assert.match(h.element('status').textContent, /中断确认超时/);
  const replacement = await connect(h);
  await socket.message(socket.sent.at(-1));
  await playChunk(replacement);
  assert.equal(h.contexts[0].nodes.length, 1);
});

test('a late interrupt reply cannot unlock audio even when the timer is delayed', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('interrupt').click();
  const ack = socket.sent.at(-1);
  h.time.now += 15000;
  await socket.message(ack);
  assert.equal(socket.readyState, 3);
  await playChunk(socket);
  assert.equal(h.contexts.length, 0);
});

test('disconnect and pagehide retire the wait, including an already selected timer', async t => {
  const h = await harness(); t.after(() => h.dispose());
  await connect(h);
  const timers = () => [...h.time.timers.values()].filter(timer => timer.at === 15000);
  await h.element('interrupt').click();
  assert.equal(timers().length, 1);
  const stale = timers()[0].callback;
  await h.element('connect').click();
  assert.equal(timers().length, 0);
  const next = await connect(h);
  await h.element('interrupt').click();
  stale();
  assert.equal(next.readyState, 1);
  await playChunk(next);
  assert.equal(h.contexts.length, 0);
  await h.window.emit('pagehide');
  assert.equal(timers().length, 0);
});

test('a rejected interrupt stops the session without waiting for a reply it cannot receive', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  socket.bufferedAmount = 2 * 1024 * 1024;
  await h.element('interrupt').click();
  assert.equal(socket.readyState, 3);
  assert.equal(h.contexts[0].state, 'closed');
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start']);
  assert.match(h.element('status').textContent, /中断未发送/);
});

function timedPcm(offset, samples, {rate = 24000, channels = 1, streamId = 'speech', value = 0} = {}) {
  const buffer = Buffer.alloc(samples * channels * 2);
  for (let i = 0; i < samples; i++) {
    for (let c = 0; c < channels; c++) buffer.writeInt16LE(value + c, (i * channels + c) * 2);
  }
  return {type: 'audio', sampleRate: rate, channels, streamId, startSample: offset, data: buffer.toString('base64')};
}

test('timed speech starts on the first frame and preserves every stereo sample in a burst', async t => {
  for (const samples of [240, 480]) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    const frames = 3 * 24000 / samples;
    for (let i = 0; i < frames; i++) {
      await socket.message(timedPcm(i * samples, samples, {channels: 2, value: i - 160}));
      if (!i) assert.equal(h.contexts[0].nodes[0].when, 0.008);
    }
    await socket.message({type: 'turn_end'});
    assert.equal(h.contexts.length, 1);
    const context = h.contexts[0];
    assert.equal(context.state, 'running');
    assert.ok(context.nodes.length <= 32);
    let count = 0;
    for (const node of context.nodes) {
      assert.ok(Math.abs(node.when - 0.008 - count / 24000) < 1e-9);
      const left = node.buffer.getChannelData(0), right = node.buffer.getChannelData(1);
      assert.ok(left.length <= 24000);
      for (let i = 0; i < left.length; i++, count++) {
        const sent = Math.floor(count / samples) - 160;
        assert.equal(left[i], sent / 32768);
        assert.equal(right[i], (sent + 1) / 32768);
      }
    }
    assert.equal(count, 72000);
  }
});

test('sample gaps, repeats, format changes, uncertain positions and turn boundaries split queued PCM', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  const frames = [
    timedPcm(0, 240), timedPcm(240, 240),
    timedPcm(481, 240), timedPcm(481, 240),
    timedPcm(721, 240, {streamId: 'b'}),
    timedPcm(961, 240, {streamId: 'b', channels: 2}),
    timedPcm(1201, 480, {streamId: 'b', channels: 2, rate: 48000}),
    {type: 'turn_end'},
    timedPcm(1681, 480, {streamId: 'b', channels: 2, rate: 48000}),
    timedPcm(-1, 240), timedPcm(239, 240), timedPcm(Number.MAX_SAFE_INTEGER, 240),
    timedPcm(0, 240, {streamId: ' '}), timedPcm(240, 240, {streamId: ' '}),
    timedPcm(0, 240, {streamId: 'a'.repeat(129)}), timedPcm(240, 240, {streamId: 'a'.repeat(129)})
  ];
  for (const frame of frames) await socket.message(frame);
  const context = h.contexts[0];
  assert.equal(context.nodes.length, 0);
  context.state = 'running'; resume.resolve(); await settle();
  assert.deepEqual(context.nodes.map(node => node.buffer.duration), [0.02, ...Array(13).fill(0.01)]);
});

test('a held tail is scheduled on source completion and retired handlers cannot release a replacement tail', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  async function burst() {
    for (let i = 0; i < 20; i++) await socket.message(timedPcm(i * 480, 480));
    const context = h.contexts.at(-1);
    assert.equal(context.nodes.length, 16);
    return context;
  }
  const first = await burst();
  const ended = first.nodes[0].onended;
  await h.element('interrupt').click();
  assert.equal(first.state, 'closed');
  await socket.message(socket.sent.at(-1));
  const next = await burst();
  ended();
  assert.equal(next.nodes.length, 16);
  next.nodes[0].onended();
  assert.equal(next.nodes.length, 17);
  assert.equal(next.nodes[16].buffer.duration, 0.08);
  assert.ok(Math.abs(next.nodes[16].when - 0.328) < 1e-9);
});

test('a suspended burst retains the playback timeout and bounded groups of raw samples', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  for (let i = 0; i < 150; i++) await socket.message(timedPcm(i * 480, 480));
  const context = h.contexts[0];
  assert.equal(context.resumeCalls, 1);
  assert.equal(context.state, 'suspended');
  await h.time.tick(30001);
  assert.equal(context.state, 'closed');
  resume.resolve(); await settle();
  assert.equal(context.nodes.length, 0);
});

test('merged PCM respects the part and byte ceilings and the total time limit', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  for (let i = 0; i < 101; i++) await socket.message(timedPcm(i, 1));
  for (const offset of [0, 18000]) await socket.message(timedPcm(offset, 18000, {channels: 16, rate: 48000}));
  const context = h.contexts[0];
  context.state = 'running'; resume.resolve(); await settle();
  assert.deepEqual(context.nodes.map(node => node.buffer.duration), [100 / 24000, 1 / 24000, 0.375, 0.375]);
  for (let i = 0; i < 15; i++) await socket.message(timedPcm(i * 24000, 24000));
  assert.equal(context.state, 'closed');
  assert.ok(context.nodes.every(node => node.stopped));
});



test('an exact 15 seconds fits after grouping but one more sample overflows', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  for (let i = 0; i < 600; i++) await socket.message(timedPcm(i * 600, 600));
  const context = h.contexts[0];
  assert.equal(context.state, 'suspended');
  await socket.message(timedPcm(360000, 1));
  assert.equal(context.state, 'closed');
  assert.equal(h.contexts.length, 1);
  resume.resolve(); await settle();
  assert.equal(context.nodes.length, 0);
});

test('playback shares one resume and starts waiting chunks in order only after it succeeds', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket); await playChunk(socket, 320);
  const context = h.contexts[0];
  assert.equal(context.resumeCalls, 1);
  assert.equal(context.nodes.length, 0, 'nothing scheduled during the permission wait');
  await h.time.tick(100);
  context.state = 'running';
  resume.resolve(); await settle();
  assert.deepEqual(context.nodes.map(n => n.buffer.duration), [0.01, 0.02]);
  assert.equal(context.nodes[1].when, context.nodes[0].when + 0.01);
  await h.time.tick(30000);
  assert.equal(context.state, 'running');
});

test('more chunks cannot renew playback setup and a late resume cannot play the discarded queue', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  const context = h.contexts[0];
  await h.time.tick(29999);
  await playChunk(socket);
  assert.equal(context.state, 'suspended');
  await h.time.tick(1);
  assert.equal(context.state, 'closed');
  resume.resolve(); await settle();
  assert.equal(context.nodes.length, 0);
  assert.equal(socket.readyState, 1);
});

test('an overdue playback resume loses even before a throttled timeout callback runs', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  const context = h.contexts[0];
  h.time.now += 30000;
  context.state = 'running';
  resume.resolve(); await settle();
  assert.equal(context.state, 'closed');
  assert.equal(context.nodes.length, 0);
});

test('rejected playback releases its context and the next chunk can play normally', async t => {
  const options = {resume: deferred()};
  const h = await harness(options); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket); options.resume.reject(new Error('denied')); await settle();
  assert.equal(h.contexts[0].state, 'closed');
  options.resume = null;
  await playChunk(socket);
  assert.ok(h.contexts[1].nodes[0].started);
});

test('interrupt, mute and disconnect retire a pending resume independently of replacement playback', async t => {
  for (const id of ['interrupt', 'sound', 'connect']) {
    const resume = deferred(), options = {resume};
    const h = await harness(options); t.after(() => h.dispose());
    let socket = await connect(h);
    await playChunk(socket);
    const retired = h.contexts[0];
    await h.element(id).click();
    assert.equal(retired.state, 'closed');
    options.resume = null;
    if (id === 'connect') socket = await connect(h);
    if (id === 'interrupt') await socket.message(socket.sent.at(-1));
    if (id === 'sound') await h.element('sound').click();
    await playChunk(socket);
    resume.resolve(); await h.time.tick(30001);
    assert.equal(retired.nodes.length, 0);
    assert.equal(h.contexts[1].state, 'running');
    assert.ok(h.contexts[1].nodes[0].started);
  }
});

test('a paused source is reclaimed even with no subsequent audio', async t => {
  const options = {};
  const h = await harness(options); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  const context = h.contexts[0], original = context.nodes[0];
  options.resume = deferred();
  context.state = 'suspended';
  context.onstatechange?.();
  await h.time.tick(29999);
  assert.equal(context.state, 'suspended');
  context.onstatechange?.();
  await h.time.tick(1);
  assert.equal(context.state, 'closed');
  assert.equal(context.resumeCalls, 1);
  assert.ok(original.stopped && original.disconnected);
  assert.equal(socket.readyState, 1);
});

test('a resumed context keeps its sources and a retired state notification cannot stop its successor', async t => {
  const options = {};
  const h = await harness(options); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  const context = h.contexts[0], onChange = context.onstatechange;
  options.resume = deferred();
  context.state = 'interrupted';
  onChange?.();
  await playChunk(socket);
  assert.equal(context.nodes.length, 1);
  context.state = 'running';
  onChange?.();
  options.resume.resolve(); await settle();
  await h.time.tick(30000);
  assert.equal(context.state, 'running');
  assert.equal(context.nodes.length, 2);
  assert.equal(typeof onChange, 'function');
  await h.element('interrupt').click();
  assert.equal(context.onstatechange, null);
  await socket.message(socket.sent.at(-1));
  options.resume = null;
  await playChunk(socket);
  onChange();
  await h.time.tick(30000);
  assert.equal(h.contexts[1].state, 'running');
  assert.ok(!h.contexts[1].nodes[0].stopped);
});

test('suspended playback enforces both queue bounds before scheduling any source', async t => {
  for (const [chunks, samples] of [[33, 160], [2, 128000]]) {
    const resume = deferred();
    const h = await harness({resume}); t.after(() => h.dispose());
    const socket = await connect(h);
    for (let i = 0; i < chunks; i++) await playChunk(socket, samples);
    assert.equal(h.contexts[0].state, 'closed');
    resume.resolve(); await settle();
    assert.equal(h.contexts[0].nodes.length, 0);
  }
});

test('late microphone permission cannot capture into a replacement session; disconnect stops playback', async t => {
  const h = await harness(); t.after(() => h.dispose());
  h.element('token').value = 'synthetic-token-✓';
  await connect(h); await mode(h, 'audio');
  const recording = h.element('record').click(); await settle();
  assert.equal(h.captures.length, 1);
  await h.element('connect').click(); await settle();
  const replacement = await connect(h);
  const media = h.stream(); h.captures[0].resolve(media); await recording; await settle();
  assert.equal(media.track.readyState, 'ended');
  assert.equal(h.worklets.length, 0, 'a stale permission result must never start a worklet');
  assert.equal(replacement.sent.filter(wire => payload(wire).type === 'audio').length, 0);
  assert.ok(!replacement.url.includes('synthetic-token'));
  assert.ok(replacement.protocols.some(item => item.startsWith('bearer.')));
  await replacement.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  assert.ok(h.contexts.some(context => context.nodes.some(node => node.started)), 'normal received PCM must play');
  await h.element('connect').click(); await settle();
  assert.ok(h.contexts.every(context => context.state === 'closed'));
  assert.equal(h.sandbox.localStorage.values.size, 0);
  assert.equal(h.sandbox.sessionStorage.values.size, 0);
});

test('interrupt disposes a pending worklet and a subsequent recording still sends valid mono PCM', async t => {
  const h = await harness({delayModule: true}); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const first = h.element('record').click(); await settle();
  const old = h.stream(); h.captures[0].resolve(old); await settle();
  assert.equal(h.modules.length, 1);
  await h.element('interrupt').click(); await settle();
  assert.equal(old.track.readyState, 'ended', 'interrupt must stop tracks before module resolution');
  assert.equal(h.contexts[0].state, 'closed');
  h.modules[0].resolve(); await first; await settle();
  assert.equal(h.worklets.length, 0);
  const second = h.element('record').click(); await settle();
  const active = h.stream(); h.captures[1].resolve(active); await settle();
  h.modules[1].resolve(); await second; await settle();
  assert.equal(h.worklets.length, 1, 'fresh recording must succeed after cancellation');
  await h.worklets[0].port.emit('message', {data: new Float32Array(480).fill(0.25)});
  await h.element('record').click(); await settle();
  const frames = socket.sent.map(payload), audio = frames.find(frame => frame.type === 'audio');
  assert.ok(audio, 'normal capture must send a nonempty recording');
  assert.equal(audio.sampleRate, 16000); assert.equal(audio.channels, 1);
  assert.equal(Buffer.from(audio.data, 'base64').length, 320);
  assert.equal(frames.at(-1).type, 'turn_end');
  assert.equal(active.track.readyState, 'ended');
  assert.ok(h.worklets[0].disconnected);
  assert.ok(h.contexts.every(context => context.state === 'closed'));
});

test('a delayed image read cannot cross disconnect/reconnect or interruption', async t => {
  const h = await harness(); t.after(() => h.dispose());
  await connect(h); await mode(h, 'image');
  const image = deferred(); h.element('file').files = [{type: 'image/png', size: 4, arrayBuffer: () => image.promise}];
  const read = h.element('file').emit('change'); await settle();
  await h.element('connect').click(); await settle(); const next = await connect(h);
  image.resolve(new Uint8Array([1, 2, 3, 4]).buffer); await read; await settle();
  assert.equal(next.sent.filter(wire => payload(wire).type === 'image').length, 0);
  const second = deferred(); h.element('file').files = [{type: 'image/png', size: 4, arrayBuffer: () => second.promise}];
  const interrupted = h.element('file').emit('change'); await settle(); await h.element('interrupt').click();
  second.resolve(new Uint8Array([5, 6, 7, 8]).buffer); await interrupted; await settle();
  assert.equal(next.sent.filter(wire => payload(wire).type === 'image').length, 0);
  assert.equal(h.element('file').value, '');
});

test('microphone permission timeout allows retry and retires late tracks in the same session', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  let settled = false;
  const first = h.element('record').click().then(() => { settled = true; });
  await h.time.tick(29999);
  assert.equal(h.element('record').disabled, true);
  await h.time.tick(1);
  assert.ok(settled, 'retire the setup handler even if the browser prompt remains unanswered');
  assert.equal(h.element('record').disabled, false);
  assert.match(h.element('toast').textContent, /超时/);
  const next = h.element('record').click(); await settle();
  const fresh = h.stream(); h.captures[1].resolve(fresh); await next;
  const late = h.stream(); h.captures[0].resolve(late); await first; await settle();
  assert.equal(late.track.stops, 1);
  assert.equal(fresh.track.readyState, 'live');
  assert.equal(h.worklets.length, 1);
  await h.worklets[0].port.emit('message', {data: new Float32Array(480).fill(.2)});
  await h.time.tick(14999);
  assert.equal(fresh.track.readyState, 'live');
  await h.time.tick(1);
  assert.equal(fresh.track.stops, 1);
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'audio', 'turn_end']);
});

test('worklet startup shares the permission deadline and a late module cannot revive capture', async t => {
  const h = await harness({delayModule: true}); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const first = h.element('record').click();
  await h.time.tick(29500);
  const stream = h.stream(); h.captures[0].resolve(stream); await settle();
  assert.equal(h.modules.length, 1);
  await h.time.tick(499);
  assert.equal(stream.track.readyState, 'live');
  await h.time.tick(1);
  assert.equal(stream.track.stops, 1);
  assert.equal(h.contexts[0].state, 'closed');
  assert.equal(h.element('record').disabled, false);
  h.modules[0].resolve(); await first; await settle();
  assert.equal(h.worklets.length, 0);
  assert.equal(stream.track.stops, 1);
  assert.equal(socket.sent.length, 1);
});

test('an unresolved audio resume releases tracks, context and worklet at the setup deadline', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const pending = h.element('record').click(); await settle();
  const stream = h.stream(); h.captures[0].resolve(stream); await settle();
  assert.equal(h.worklets.length, 1);
  const source = h.contexts[0].nodes.find(node => node.mediaStream);
  assert.equal(source.connections, 0, 'suspended setup cannot spend the producer sample budget');
  await h.time.tick(30000);
  assert.equal(stream.track.stops, 1);
  assert.equal(h.contexts[0].state, 'closed');
  assert.ok(h.worklets[0].disconnected);
  assert.equal(h.worklets[0].port.onmessage, null);
  assert.equal(h.element('record').disabled, false);
  resume.resolve(); await pending; await settle();
  assert.equal(source.connections, 0);
  assert.equal(socket.sent.length, 1);
  assert.equal(h.element('record').classList.contains('recording'), false);
});

test('capture attaches its live source only when the receiver can consume the first block', async t => {
  const resume = deferred();
  const h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const pending = h.element('record').click(); await settle();
  const stream = h.stream(); h.captures[0].resolve(stream); await settle();
  const source = h.contexts[0].nodes.find(node => node.mediaStream);
  assert.equal(source.connections, 0);
  h.contexts[0].state = 'running';
  resume.resolve(); await pending;
  assert.equal(source.connections, 1);
  await h.worklets[0].port.emit('message', {data: new Float32Array(6).fill(0.5)});
  await h.element('record').click();
  assert.equal(socket.sent.length, 3);
  const frame = socket.sent[1].frame ?? socket.sent[1];
  assert.deepEqual(Buffer.from(frame.data, 'base64'), Buffer.from([0, 64, 0, 64]));
  assert.equal(stream.track.stops, 1);
});

test('image read timeout cannot transmit late bytes or release a replacement read', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'image');
  const read = operation => {
    h.element('file').files = [{type: 'image/png', size: 3, arrayBuffer: () => operation.promise}];
    return h.element('file').emit('change');
  };
  const a = deferred(), b = deferred();
  let settled = false;
  const pending = read(a).then(() => { settled = true; });
  await h.time.tick(30000);
  assert.ok(settled);
  assert.equal(h.element('image').disabled, false);
  assert.match(h.element('toast').textContent, /超时/);
  const next = read(b); await settle();
  a.resolve(new Uint8Array([7,8,9]).buffer); await pending; await settle();
  assert.equal(h.element('image').disabled, true);
  assert.equal(socket.sent.length, 1);
  b.resolve(new Uint8Array([1,2,3]).buffer); await next;
  assert.equal(h.element('image').disabled, false);
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'image', 'turn_end']);
  assert.equal(payload(socket.sent[1]).data, 'AQID');
});

test('a delayed setup timer cannot allow expired permission or image reads to publish', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const recording = h.element('record').click(); await settle();
  h.time.now = 30001;
  const media = h.stream(); h.captures[0].resolve(media); await recording;
  assert.equal(media.track.stops, 1);
  assert.equal(h.worklets.length, 0);
  await mode(h, 'image');
  const image = deferred();
  h.element('file').files = [{type: 'image/png', size: 1, arrayBuffer: () => image.promise}];
  const pending = h.element('file').emit('change');
  h.time.now += 30000;
  image.resolve(new Uint8Array([1]).buffer); await pending;
  assert.equal(socket.sent.length, 1);
  assert.equal(h.element('image').disabled, false);
});

test('interruption retires an unanswered permission handler without a future timeout notification', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  let settled = false;
  const pending = h.element('record').click().then(() => { settled = true; });
  await h.element('interrupt').click(); await settle();
  await socket.message(socket.sent.at(-1));
  assert.ok(settled);
  await h.time.tick(31000);
  assert.doesNotMatch(h.element('toast').textContent, /超时/);
  const media = h.stream(); h.captures[0].resolve(media); await pending; await settle();
  assert.equal(media.track.stops, 1);
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'interrupt']);
});

test('a stalled WebSocket handshake retires exactly once and a late open cannot replace a retry', async t => {
  const h = await harness(); t.after(() => h.dispose());
  await h.element('debug-tab').click(); await h.element('connect').click();
  const first = h.sockets[0];
  await h.time.tick(14999);
  assert.equal(first.readyState, 0);
  await h.time.tick(1);
  assert.equal(first.readyState, 3);
  assert.match(h.element('status').textContent, /超时/);
  assert.equal(h.element('observe-activity').disabled, false);
  const retry = await connect(h);
  await first.open(); await settle();
  assert.equal(first.sent.length, 0);
  assert.equal(first.readyState, 3);
  await h.time.tick(16000);
  assert.equal(retry.readyState, 1);
  assert.equal(h.element('send').disabled, false);
  assert.equal(h.sockets.length, 2, 'timeouts must not retry on their own');
});

test('a late open cannot send a start frame even if the browser delayed its timer', async t => {
  const h = await harness(); t.after(() => h.dispose());
  await h.element('debug-tab').click(); await h.element('connect').click();
  h.time.now += 15001;
  const stale = h.sockets[0];
  await stale.open(); await settle();
  assert.equal(stale.sent.length, 0);
  assert.equal(stale.readyState, 3);
  assert.match(h.element('status').textContent, /超时/);
});

test('manual disconnect retires a handshake without shortening the replacement budget', async t => {
  const h = await harness(); t.after(() => h.dispose());
  await h.element('debug-tab').click(); await h.element('connect').click();
  await h.time.tick(14000);
  await h.element('connect').click(); await h.element('connect').click();
  await h.time.tick(14999);
  const replacement = h.sockets[1];
  assert.equal(replacement.readyState, 0);
  await replacement.open(); await settle();
  assert.equal(payload(replacement.sent[0]).type, 'start');
  await h.time.tick(16000);
  assert.equal(replacement.readyState, 1);
  assert.doesNotMatch(h.element('status').textContent, /超时/);
});

test('changing input mode retires an unanswered image read before re-entering image mode', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'image');
  const image = deferred();
  h.element('file').files = [{type: 'image/png', size: 1, arrayBuffer: () => image.promise}];
  let done = false;
  const reading = h.element('file').emit('change').then(() => { done = true; });
  await mode(h, 'text'); await mode(h, 'image');
  assert.equal(h.element('image').disabled, false);
  assert.ok(done);
  image.resolve(new Uint8Array([1]).buffer); await reading;
  assert.equal(socket.sent.length, 1);
});

// Each native send increases bufferedAmount before JavaScript returns to the event loop.
async function deliverTurn(h, kind) {
  const value = '合计 € 😀\n"\\';
  if (kind === 'image') {
    const file = h.element('file');
    file.files = [{type: 'image/png', size: 4, arrayBuffer: async () => new Uint8Array([3, 1, 4, 1]).buffer}];
    await file.emit('change');
  } else {
    await mode(h, kind);
    if (kind === 'audio') {
      const recording = h.element('record').click(); await settle();
      h.captures.at(-1).resolve(h.stream()); await recording;
      await h.worklets.at(-1).port.emit('message', {data: new Float32Array(480).fill(0.25)});
      await h.element('record').click();
    } else {
      h.element('speaker').value = '李';
      h.element('start-time').value = '0';
      h.element('end-time').value = '10';
      await submit(h, value);
    }
  }
  await settle();
  return value;
}

for (const kind of ['text', 'transcript', 'image', 'audio']) {
  test(kind + ' occupies the local send buffer together with its boundary or sends neither', async t => {
    for (const envelope of [false, true]) {
      const h = await harness(); t.after(() => h.dispose());
      const socket = await connect(h);
      h.element('use-envelope').checked = envelope;
      const send = socket.send.bind(socket);
      socket.send = json => { send(json); socket.bufferedAmount += Buffer.byteLength(json); };
      await deliverTurn(h, kind);
      assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', kind, 'turn_end']);
      const used = socket.bufferedAmount;
      const pending = h.element('pending-count').textContent;
      socket.bufferedAmount = 2097152 - used + 1;
      const value = await deliverTurn(h, kind);
      assert.equal(socket.sent.length, 3, 'a one-byte shortage must not strand a payload');
      assert.equal(h.element('pending-count').textContent, pending);
      assert.equal(socket.readyState, 1);
      if (kind === 'text' || kind === 'transcript') assert.equal(h.element('message').value, value);
      socket.bufferedAmount = 2097152 - used;
      await deliverTurn(h, kind);
      assert.equal(socket.bufferedAmount, 2097152);
      assert.equal(socket.sent.length, 5);
      const [body, end] = socket.sent.slice(-2);
      assert.equal(payload(body).type, kind);
      assert.equal(payload(end).type, 'turn_end');
      if (envelope) {
        assert.equal(body.correlationId, end.correlationId);
        assert.equal(body.turnId, end.turnId);
        assert.notEqual(body.id, end.id);
      }
    }
  });
}

test('an unexpected boundary failure disconnects the partial turn without replaying its payload', async t => {
  for (const fault of ['closing', 'throws']) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    const send = socket.send.bind(socket);
    socket.send = json => {
      if (payload(JSON.parse(json)).type === 'turn_end') throw Error('simulated network failure');
      send(json);
      if (fault === 'closing') socket.readyState = 2;
    };
    await submit(h, 'synthetic');
    assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'text']);
    assert.notEqual(socket.readyState, 1);
    assert.match(h.element('status').textContent, /轮次发送不完整/);
    assert.equal(h.element('message').value, 'synthetic');
    assert.equal(h.element('pending-count').textContent, '0');
    const replacement = await connect(h);
    assert.equal(replacement.sent.length, 1);
    await submit(h, 'next');
    assert.deepEqual(replacement.sent.map(payload).map(frame => frame.type), ['start', 'text', 'turn_end']);
    assert.equal(payload(replacement.sent[1]).text, 'next');
  }
});

test('RTT records only the first correlated reply; pending/log/particles stay bounded', async t => {
  const h = await harness(); t.after(() => h.dispose()); const socket = await connect(h);
  await mode(h, 'text'); await submit(h, 'synthetic request');
  const request = socket.sent.find(wire => payload(wire).type === 'text'); assert.equal(request.type, 'envelope');
  await h.time.tick(25);
  await socket.message({type: 'text', text: 'unrelated'});
  assert.ok(h.element('first-response').textContent.includes('—'));
  const reply = {...request, id: randomUUID(), causationId: request.id, frame: {type: 'text', text: 'first'}};
  await socket.message(reply);
  const first = h.element('first-response').textContent; assert.equal(parseFloat(first), 25);
  await h.time.tick(50); await socket.message({...reply, id: randomUUID(), frame: {type: 'text', text: 'second'}});
  assert.equal(h.element('first-response').textContent, first);
  for (let index = 0; index < 160; index++) await submit(h, 'synthetic-' + index);
  assert.equal(Number(h.element('pending-count').textContent), 64);
  assert.ok(h.element('feed').children.length <= 80);
  assert.ok(h.element('flow-particles').children.length <= 32);
  assert.ok(h.time.frames.size <= 1);
  h.motion.matches = true; await h.motion.emit('change');
  assert.equal(h.time.frames.size, 0); assert.equal(h.element('flow-particles').children.length, 0);
  await h.time.tick(61001); assert.equal(Number(h.element('pending-count').textContent), 0);
  const sent = socket.sent.length; socket.bufferedAmount = 2097151;
  await submit(h, 'must fit as a whole frame');
  assert.equal(socket.sent.length, sent, 'the next payload must fit within the outbound byte budget');
  socket.bufferedAmount = 0;
  await socket.message({type: 'text', text: 'x'.repeat(5000)});
  assert.ok(h.element('feed').lastChild.textContent.length < 1000, 'only a bounded payload preview belongs in DOM');
  await socket.message({type: 'text', text: '<img src=x onerror="unexpected()">'});
  assert.equal(h.element('feed').querySelectorAll('img').length, 0);
  await h.element('clear').click();
  assert.equal(h.element('feed').children.length, 0);
  assert.ok(!h.element('node-recent').textContent.includes('unexpected()'));
  assert.ok(!h.element('overview-recent').textContent.includes('unexpected()'));
});

test('metadata polling has one owned request and stops on hidden/pagehide', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  assert.equal(h.fetches.length, 1); assert.equal(h.fetches.filter(item => item.active).length, 1);
  await h.time.tick(1000); assert.equal(h.fetches.length, 1, 'do not overlap a slow request');
  await h.hide(); assert.ok(h.fetches[0].aborted); assert.equal(h.fetches.filter(item => item.active).length, 0);
  await h.time.tick(10000); assert.equal(h.fetches.length, 1);
  h.document.hidden = false; h.document.visibilityState = 'visible'; await h.document.emit('visibilitychange'); await settle();
  assert.equal(h.fetches.length, 2);
  await h.element('refresh-runtime').click(); await settle();
  await h.time.tick(0); // Let the aborted request's replacement enter its next task.
  assert.equal(h.fetches.filter(item => item.active).length, 1);
  const waiting = h.fetches.at(-1);
  await h.time.tick(5001); assert.ok(waiting.aborted, 'a slow metadata read needs a finite deadline');
  assert.ok(h.fetches.filter(item => item.active).length <= 1);
  await h.window.emit('pagehide'); await settle();
  const count = h.fetches.length; await h.time.tick(20000); assert.equal(h.fetches.length, count);
  assert.equal(h.fetches.filter(item => item.active).length, 0);
  await h.window.emit('pageshow', {persisted: true}); await settle(); await h.time.tick(0);
  assert.equal(h.fetches.length, count + 1, 'BFCache restoration must restart metadata polling');
  assert.equal(h.sockets.length, 0, 'restoration must not create a session or restart media');
});

function respond(request, data, status = 200) {
  request.active = false;
  request.operation.resolve({ok: status === 200, status, json: () => Promise.resolve(data)});
  return settle();
}
const activityReads = h => h.fetches.filter(item => item.url.startsWith('/api/activity'));
const runtimeReads = h => h.fetches.filter(item => item.url === '/api/runtime');

test('a token change after a failed initial snapshot enables advertised activity exactly once', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  await respond(h.fetches[0], null, 401);
  assert.equal(h.element('runtime-status').textContent, '需要访问令牌');
  assert.equal(activityReads(h).length, 0);
  h.element('token').value = 'fixture';
  await h.element('token').emit('change');
  await respond(runtimeReads(h).at(-1), observedRuntime());
  assert.equal(activityReads(h).length, 1);
  assert.equal(activityReads(h)[0].config.headers.Authorization, 'Bearer fixture');
  await respond(activityReads(h)[0], activityPage('a', [activityEvent(1)]));
  assert.equal(h.element('task-total').textContent, '1');
  await h.time.tick(1000);
  await respond(runtimeReads(h).at(-1), observedRuntime());
  assert.equal(activityReads(h).length, 2, 'metadata must not overlap an existing activity fetch');
  assert.equal(activityReads(h)[1].url, '/api/activity?after=1');
});

test('one metadata deadline covers headers and a stuck body and fences late JSON', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const body = deferred(), original = h.fetches[0];
  await h.time.tick(4900);
  await respond(original, body.promise);
  await h.time.tick(99);
  assert.equal(original.config.signal.aborted, false);
  await h.time.tick(1);
  assert.ok(original.aborted);
  assert.match(h.element('runtime-status').textContent, /离线/);
  await h.time.tick(999); assert.equal(h.fetches.length, 1);
  await h.time.tick(1); assert.equal(h.fetches.length, 2);
  await respond(h.fetches[1], runtime());
  const stale = observedRuntime(); stale.runtime.javaVersion = 'stale';
  body.resolve(stale); await settle();
  assert.doesNotMatch(h.element('runtime-version').textContent, /stale/);
  assert.equal(activityReads(h).length, 0);
  await h.time.tick(1000); assert.equal(h.fetches.length, 3);
});

test('refresh and BFCache restoration detach old pending bodies without waiting for rejection', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const old = deferred(), oldPage = deferred();
  await respond(h.fetches[0], old.promise);
  await h.element('refresh-runtime').click();
  assert.ok(h.fetches[0].aborted);
  assert.equal(h.fetches.length, 2);
  await respond(h.fetches[1], observedRuntime());
  await respond(activityReads(h)[0], oldPage.promise);
  await h.window.emit('pagehide');
  await h.time.tick(10000);
  assert.equal(h.fetches.length, 3);
  await h.window.emit('pageshow', {persisted: true}); await settle();
  assert.equal(runtimeReads(h).length, 3);
  assert.equal(activityReads(h).length, 2);
  await respond(activityReads(h)[1], activityPage('new', [activityEvent(1, {preview: 'fresh'})]));
  old.reject(new Error('late failure')); oldPage.resolve(activityPage('old', [activityEvent(2)])); await settle();
  assert.match(h.element('scene-nodes').textContent, /fresh/);
  assert.equal(h.element('runtime-status').textContent, '运行时在线');
  await h.time.tick(700);
  assert.equal(activityReads(h).at(-1).url, '/api/activity?after=1');
  assert.equal(activityReads(h).length, 3);
});

test('activity retries a timeout and transient HTTP failures at the retained cursor, pauses on 401', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const latest = () => activityReads(h).at(-1);
  await respond(h.fetches[0], observedRuntime());
  await respond(latest(), activityPage('x', [activityEvent(1, {preview: 'earlier'})]));
  await h.time.tick(700);
  const body = deferred(), stuck = latest();
  await respond(stuck, body.promise);
  await h.time.tick(5000);
  assert.ok(stuck.aborted);
  await h.time.tick(1999);
  assert.equal(activityReads(h).length, 2);
  await h.time.tick(1);
  assert.equal(activityReads(h).length, 3);
  assert.equal(latest().url, '/api/activity?after=1');
  await respond(latest(), null, 503);
  await h.time.tick(1999); assert.equal(activityReads(h).length, 3);
  await h.time.tick(1); assert.equal(activityReads(h).length, 4);
  await respond(latest(), activityPage('x', [activityEvent(2, {preview: 'latest'})]));
  body.resolve(activityPage('x', [activityEvent(3, {preview: 'stale'})])); await settle();
  assert.match(h.element('scene-nodes').textContent, /latest/);
  assert.doesNotMatch(h.element('scene-nodes').textContent, /stale/);
  await h.time.tick(700);
  assert.equal(latest().url, '/api/activity?after=2');
  await respond(latest(), null, 401);
  assert.equal(h.element('task-total').textContent, '0');
  assert.doesNotMatch(h.element('scene-nodes').textContent, /earlier|latest/);
  await respond(runtimeReads(h).at(-1), observedRuntime());
  await h.time.tick(5000);
  assert.equal(activityReads(h).length, 5);
  await h.element('activity-refresh').click();
  assert.equal(activityReads(h).length, 6);
  assert.equal(latest().url, '/api/activity?after=0');
});

test('metadata authorization loss discards task details and fences the pending activity page', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  await respond(h.fetches[0], observedRuntime());
  await respond(activityReads(h)[0], activityPage('a', [activityEvent(1, {preview: 'retired'})]));
  await h.element('scene-nodes').querySelector('.task-card').click();
  await h.time.tick(1000);
  const page = deferred();
  await respond(activityReads(h)[1], page.promise);
  await respond(runtimeReads(h)[1], null, 401);
  assert.ok(activityReads(h)[1].aborted);
  page.resolve(activityPage('a', [activityEvent(2, {preview: 'stale'})])); await settle();
  assert.equal(h.element('overview-details').hidden, true);
  assert.doesNotMatch(h.element('task-detail').textContent, /retired|stale/);
  assert.equal(h.element('task-total').textContent, '0');
  await h.time.tick(1000);
  await respond(runtimeReads(h)[2], observedRuntime());
  assert.equal(activityReads(h)[2].url, '/api/activity?after=0');
});

test('expired metadata loses to the deadline even when the timer task has not run yet', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const body = deferred();
  await respond(h.fetches[0], body.promise);
  h.time.now = 5001;
  body.resolve(observedRuntime()); await settle();
  assert.ok(h.fetches[0].aborted);
  assert.match(h.element('runtime-status').textContent, /离线/);
  assert.equal(activityReads(h).length, 0);
  await h.time.tick(1000);
  assert.equal(h.fetches.length, 2);
  await respond(h.fetches[1], runtime());
  assert.equal(h.element('runtime-status').textContent, '运行时在线');
});

test('changing a token drops the old projection, waits for support and restarts at zero', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  await respond(h.fetches[0], observedRuntime());
  await respond(activityReads(h)[0], activityPage('a', [activityEvent(1, {preview: 'previous'})]));
  await h.time.tick(700);
  h.element('token').value = 'replacement';
  await h.element('token').emit('change');
  assert.equal(h.element('task-total').textContent, '0');
  assert.ok(activityReads(h)[1].aborted);
  assert.equal(activityReads(h).length, 2);
  await respond(runtimeReads(h).at(-1), runtime());
  await h.time.tick(1000);
  assert.equal(activityReads(h).length, 2, 'older metadata never enables automatic activity');
  await respond(runtimeReads(h).at(-1), observedRuntime());
  assert.equal(activityReads(h).length, 3);
  assert.equal(activityReads(h)[2].url, '/api/activity?after=0');
  assert.equal(activityReads(h)[2].config.headers.Authorization, 'Bearer replacement');
});

test('only forward pagination can bypass the activity retry delay', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const latest = () => activityReads(h).at(-1);
  await respond(h.fetches[0], observedRuntime());
  await respond(latest(), activityPage('x', [activityEvent(1)], {latestSeq: 2}));
  await h.time.tick(0);
  assert.equal(latest().url, '/api/activity?after=1');
  for (const nextCursor of [1, 0, 3]) {
    const count = activityReads(h).length;
    await respond(latest(), activityPage('x', [], {oldestSeq: 1, latestSeq: 2, nextCursor}));
    await h.time.tick(1999);
    assert.equal(activityReads(h).length, count, 'malformed pagination must back off');
    await h.time.tick(1);
    assert.equal(latest().url, '/api/activity?after=1');
    assert.equal(h.element('task-total').textContent, '1');
  }
  await respond(latest(), activityPage('x', [], {reset: true}));
  await h.time.tick(0);
  assert.equal(latest().url, '/api/activity?after=0');
  const reset = latest();
  await respond(reset, activityPage('x', [], {reset: true}));
  await h.time.tick(1999);
  assert.equal(latest(), reset, 'a second reset at zero cannot create a busy loop');
  await h.time.tick(1);
  assert.notEqual(latest(), reset);
});

test('a closed task inspector cannot retain a hidden preview across token replacement', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  await respond(h.fetches[0], observedRuntime());
  await respond(activityReads(h)[0], activityPage('a', [activityEvent(1, {preview: 'withdrawn'})]));
  await h.element('scene-nodes').querySelector('.task-card').click();
  assert.match(h.element('task-detail').textContent, /withdrawn/);
  await h.element('overview-close').click();
  h.element('token').value = 'new';
  await h.element('token').emit('change');
  assert.doesNotMatch(h.element('task-detail').textContent, /withdrawn/);
  assert.equal(h.element('task-detail').children.length, 0);
});

test('overloaded END restores controls for an explicit drain retry', async t => {
  const h = await harness(); t.after(() => h.dispose()); const socket = await connect(h);
  await h.element('finish').click(); assert.equal(h.element('finish').disabled, true);
  await socket.message({type: 'error', code: 'overloaded', message: 'Session input queue is full or closed'});
  assert.equal(h.element('finish').disabled, true, 'a prior data rejection must not masquerade as END rejection');
  await socket.message({type: 'error', code: 'overloaded', message: 'Session input queue is full or closed; retry end after draining'});
  assert.equal(h.element('finish').disabled, false);
  assert.equal(h.element('interrupt').disabled, false);
  await h.element('finish').click();
  assert.equal(socket.sent.filter(wire => payload(wire).type === 'end').length, 2);
});

test('overview and debug are distinct views; observer data is real and ambient flight is bounded', async t => {
  const h = await harness(); t.after(() => h.dispose());
  assert.equal(h.element('overview-view').hidden, false);
  assert.equal(h.element('debug-view').hidden, true);
  assert.equal(h.element('debug-view').hasAttribute('hidden'), true);
  assert.equal(h.sockets.length, 0);
  const kernel = h.element('scene-nodes').querySelectorAll('.graph-node')
    .find(node => node.dataset.nodeId === 'kernel-runtime');
  assert.ok(kernel, 'real JVM observer card must be clickable'); await kernel.click();
  assert.equal(h.element('overview-details').hidden, false);
  assert.equal(h.document.activeElement, h.element('overview-close'));
  assert.ok(h.element('overview-fields').textContent.includes('17.0.21'));
  assert.ok(h.element('overview-fields').textContent.includes('全运行时'));
  assert.ok(h.element('overview-description').textContent.includes('不代表某个处理器'));
  await h.document.emit('keydown', {key: 'Escape'});
  assert.equal(h.element('overview-details').hidden, true);
  assert.equal(h.document.activeElement, kernel, 'Escape must restore focus to the selected observer');
  await kernel.click(); await h.element('overview-close').click();
  assert.equal(h.element('overview-details').hidden, true);
  assert.equal(h.document.activeElement, kernel, 'Close button must restore the same observer focus');
  await kernel.click();
  await h.element('enter-debug').click(); await settle();
  assert.equal(h.element('overview-view').hidden, true);
  assert.equal(h.element('debug-view').hidden, false);
  assert.equal(h.sandbox.location.hash, '#debug');
  assert.equal(h.document.activeElement, h.element('debug-tab'), 'routing must not focus a hidden scene node');
  assert.equal(h.sockets.length, 0, 'entering debug alone must not create a WebSocket');
  const socket = await connect(h); await mode(h, 'audio');
  const capture = h.element('record').click(); await settle();
  const controlCount = socket.sent.length;
  await h.element('workspace-tab').click(); await settle();
  assert.equal(h.element('overview-view').hidden, false);
  assert.equal(h.element('debug-view').hidden, true);
  assert.equal(h.sandbox.location.hash, '#overview');
  assert.equal(h.document.activeElement, h.element('workspace-tab'));
  const late = h.stream(); h.captures[0].resolve(late); await capture; await settle();
  assert.equal(late.track.readyState, 'ended');
  assert.equal(h.sockets.length, 1); assert.equal(socket.readyState, 1);
  assert.equal(socket.sent.length, controlCount, 'returning to overview must not send interrupt/END/probes');
  await socket.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  assert.equal(h.contexts.length, 0, 'overview may observe PCM but must not restart playback');
  await socket.message({type: 'text', text: 'actual-spatial-event'});
  const output = h.element('scene-nodes').querySelectorAll('.graph-node')
    .find(node => node.dataset.nodeId === 'client-output');
  await output.click();
  assert.ok(h.element('overview-fields').textContent.includes('当前浏览器'));
  assert.ok(h.element('overview-recent').textContent.includes('actual-spatial-event'));
  const counts = [h.element('sent-total').textContent, h.element('received-total').textContent,
    h.element('pending-count').textContent, h.element('first-response').textContent];
  for (let frame = 0; frame < 180; frame++) {
    await h.time.tick(20);
    const callbacks = [...h.time.frames.values()]; h.time.frames.clear();
    for (const callback of callbacks) callback(h.time.now);
    await settle();
    assert.ok(h.element('scene-ambient').children.length <= 24);
    assert.ok(h.element('scene-particles').children.length <= 32);
    assert.ok(h.element('scene-tokens').children.length <= 8);
    assert.ok(h.time.frames.size <= 1);
  }
  assert.deepEqual([h.element('sent-total').textContent, h.element('received-total').textContent,
    h.element('pending-count').textContent, h.element('first-response').textContent], counts,
    'ambient animation must never manufacture frame or timing observations');
  assert.equal(h.element('overview-details').hidden, false, 'poll updates must preserve an open observer drawer');
  assert.ok(h.element('overview-fields').textContent.includes('当前浏览器'));
  await h.hide();
  assert.equal(h.time.frames.size, 0);
  for (const id of ['scene-ambient', 'scene-particles', 'scene-tokens']) assert.equal(h.element(id).children.length, 0);
});

test('opt-in activity joins real frame handoffs and qualified runs; replay never manufactures transport counts', async t => {
  // A fast recursive pipeline can finish before its ingress_accepted record.
  // The viewer must join identities rather than interpreting seq as causality.
  const stage0 = {stageId: 'stage-0', stageIndex: 0, stageType: 'echo', invocationId: 'invoke-0'};
  const stage1 = {stageId: 'stage-1', stageIndex: 1, stageType: 'echo', invocationId: 'invoke-1'};
  const events = [
    activityEvent(1, {...stage0, phase: 'enter', outcome: 'observed'}),
    activityEvent(2, {...stage0, phase: 'output', outcome: 'offered', frameId: 'middle-1', causationId: 'input-1', preview: 'synthetic middle'}),
    activityEvent(3, {...stage1, phase: 'enter', outcome: 'observed', frameId: 'middle-1', preview: 'synthetic middle'}),
    activityEvent(4, {...stage1, phase: 'output', outcome: 'offered', frameId: 'output-1', causationId: 'middle-1', preview: '<b>actual bounded result</b>'}),
    activityEvent(5, {phase: 'transport_output_queued', outcome: 'queued', frameId: 'output-1', preview: '<b>actual bounded result</b>'}),
    activityEvent(6, {...stage1, phase: 'sync_return', outcome: 'returned', frameId: 'middle-1'}),
    activityEvent(7, {...stage0, phase: 'sync_return', outcome: 'returned'}),
    activityEvent(8),
    activityEvent(9, {phase: 'transport_output_written', outcome: 'netty_write', frameId: 'output-1', preview: '<b>actual bounded result</b>'}),
    activityEvent(10, {correlationId: '', runId: '', frameId: '', preview: 'unassigned raw observation'}),
    activityEvent(11, {sessionId: 'ws-stream-a-2', frameId: 'input-other-session', preview: 'same correlation in another session'}),
    // Sending text also submits TURN_END under the same correlation. Control
    // output belongs in the journal without replacing a stage's content preview.
    activityEvent(12, {...stage0, invocationId: 'invoke-control-0', phase: 'enter', outcome: 'observed', frameId: 'control-input', frameType: 'turn_end', preview: ''}),
    activityEvent(13, {...stage0, invocationId: 'invoke-control-0', phase: 'output', outcome: 'offered', frameId: 'control-middle', causationId: 'control-input', frameType: 'turn_end', preview: ''}),
    activityEvent(14, {...stage1, invocationId: 'invoke-control-1', phase: 'enter', outcome: 'observed', frameId: 'control-middle', frameType: 'turn_end', preview: ''}),
    activityEvent(15, {...stage1, invocationId: 'invoke-control-1', phase: 'output', outcome: 'offered', frameId: 'control-output', causationId: 'control-middle', frameType: 'turn_end', preview: ''}),
    activityEvent(16, {...stage1, invocationId: 'invoke-control-1', phase: 'sync_return', outcome: 'returned', frameId: 'control-middle', frameType: 'turn_end', preview: ''}),
    activityEvent(17, {...stage0, invocationId: 'invoke-control-0', phase: 'sync_return', outcome: 'returned', frameId: 'control-input', frameType: 'turn_end', preview: ''}),
    activityEvent(18, {frameId: 'control-input', frameType: 'turn_end', preview: ''}),
    activityEvent(19, {phase: 'transport_output_written', outcome: 'netty_write', frameId: 'control-output', frameType: 'turn_end', preview: ''}),
  ];
  let first = true;
  const h = await harness({runtime: observedRuntime, activity: url => {
    if (first) { first = false; return activityPage('stream-a', events); }
    const after = Number(new URL(url, 'http://fixture').searchParams.get('after'));
    return activityPage('stream-a', [], {oldestSeq: 1, latestSeq: 19, nextCursor: after});
  }}); t.after(() => h.dispose()); await settle();
  assert.equal(h.element('task-total').textContent, '2', 'equal correlation ids in different server sessions must stay separate');
  assert.equal(h.element('task-produced').textContent, '1');
  assert.ok(h.element('activity-status').textContent.includes('1 条无关联活动未串成任务'));
  const taskKey = h.element('scene-nodes').querySelectorAll('.execution-card')
    .find(node => node.dataset.stageId === 'stage-1').dataset.taskKey;
  const stage = h.element('scene-nodes').querySelectorAll('.execution-card')
    .find(node => node.dataset.taskKey === taskKey && node.dataset.stageId === 'stage-1');
  assert.ok(stage.textContent.includes('synthetic middle')); assert.ok(stage.textContent.includes('<b>actual bounded result</b>'));
  assert.ok(!stage.textContent.includes('CONTROL'), 'later TURN_END output must not obscure the content preview');
  assert.ok(stage.textContent.includes('2 次调用 · 2 次输出观测'), 'control calls and outputs still contribute to observed counts');
  assert.equal(stage.querySelectorAll('b').length, 0, 'previews are text, never markup');
  const paths = h.element('task-paths').children.filter(node => node.dataset.taskKey === taskKey);
  assert.deepEqual(paths.map(node => node.dataset.eventSeq).sort(), ['1', '3', '9'], 'late ingress still permits frame-id handoffs');
  await stage.click();
  assert.equal(h.element('overview-details').hidden, false); assert.equal(h.element('task-detail').hidden, false);
  assert.equal(h.document.activeElement, h.element('overview-close'));
  assert.ok(h.element('task-detail').textContent.includes('输入 · synthetic middle'));
  assert.ok(h.element('task-detail').textContent.includes('输出 · <b>actual bounded result</b>'));
  assert.ok(h.element('task-detail').textContent.includes('middle-1'));
  assert.ok(h.element('task-detail').textContent.includes('CONTROL · turn_end'), 'the complete retained timeline must still include control events');
  assert.equal(h.element('task-detail').querySelector('.task-event-list').children.length, 17);
  assert.ok(h.element('task-detail').textContent.includes('记录顺序'));
  assert.match(h.element('overview-description').textContent, /不(?:是|代表)整项任务完成/);
  const counts = [h.element('sent-total').textContent, h.element('received-total').textContent,
    h.element('task-total').textContent, h.element('task-produced').textContent];
  await h.element('replay-latest').click(); await paint(h, 100);
  assert.deepEqual([h.element('sent-total').textContent, h.element('received-total').textContent,
    h.element('task-total').textContent, h.element('task-produced').textContent], counts);
  assert.ok(h.element('scene-particles').children.length <= 32); assert.ok(h.element('scene-tokens').children.length <= 8);
  assert.ok(h.element('task-paths').children.length <= 24); assert.ok(h.time.frames.size <= 1);
  await h.element('run-example').click(); await settle();
  assert.equal(h.sockets.length, 0, 'preparing an example must not start a session or submit data');
  assert.equal(h.element('debug-view').hidden, false);
  const socket = await connect(h); assert.ok(socket.url.endsWith('/ws?observe=1'));
  await h.element('connect').click(); await settle(); h.element('observe-activity').checked = false;
  const unobserved = await connect(h); assert.ok(unobserved.url.endsWith('/ws'), 'observation applies explicitly to the next connection');
});

test('activity gaps, bounded task eviction and stream resets remain visible without retaining old task details', async t => {
  const initial = activityPage('stream-a', [activityEvent(1, {preview: 'old-stream-sensitive-preview'})]);
  const pages = [initial]; let latest = 1, streamId = 'stream-a';
  const h = await harness({runtime: observedRuntime, activity: url => {
    if (pages.length) return pages.shift();
    const after = Number(new URL(url, 'http://fixture').searchParams.get('after'));
    return activityPage(streamId, [], {oldestSeq: latest ? 1 : 0, latestSeq: latest, nextCursor: after});
  }}); t.after(() => h.dispose()); await settle();
  let first = h.element('scene-nodes').querySelectorAll('.task-card')[0]; await first.click();
  assert.ok(h.element('task-detail').textContent.includes('old-stream-sensitive-preview'));
  const retained = Array.from({length: 64}, (_, index) => activityEvent(index + 8, {
    correlationId: 'retained-' + index, frameId: 'retained-frame-' + index, preview: 'retained preview ' + index}));
  latest = 71;
  pages.push(activityPage(streamId, retained, {oldestSeq: 8, latestSeq: latest, nextCursor: latest, gap: true, lost: 6, incomplete: true}));
  await h.element('activity-refresh').click(); await settle(); await h.time.tick(0);
  assert.equal(h.element('task-total').textContent, '48', 'retained task groups have a hard cap');
  assert.equal(h.element('activity-gap').hidden, false); assert.ok(h.element('activity-gap').textContent.includes('丢失 6 条'));
  assert.ok(h.element('activity-gap').textContent.includes('本地移出'));
  assert.equal(h.element('overview-details').hidden, true, 'evicting the selected task must retire its detail view');
  assert.ok(!h.element('task-detail').textContent.includes('old-stream-sensitive-preview'));
  first = h.element('scene-nodes').querySelectorAll('.task-card')[0]; await first.click();
  const oldPreview = h.element('task-detail').textContent;
  assert.ok(oldPreview.includes('retained preview'));
  streamId = 'stream-b'; latest = 71;
  pages.push(activityPage(streamId, [activityEvent(71, {sessionId: 'ws-stream-b-1', correlationId: 'new-run', preview: 'new-stream-content'})]));
  // Restart is detected by stream identity even when its seq is >= our cursor.
  pages.push(activityPage(streamId, [activityEvent(1, {sessionId: 'ws-stream-b-1', correlationId: 'new-run', preview: 'new-stream-content'})]));
  latest = 1;
  await h.element('activity-refresh').click(); await settle(); await h.time.tick(0);
  assert.ok(h.fetches.filter(item => String(item.url).startsWith('/api/activity')).at(-1).url.endsWith('after=0'));
  assert.equal(h.element('task-total').textContent, '1'); assert.equal(h.element('activity-gap').hidden, true);
  assert.equal(h.element('overview-details').hidden, true, 'a prior stream task must not remain selected after reset');
  assert.ok(!h.element('task-detail').textContent.includes('retained preview'));
  assert.ok(!h.element('scene-nodes').textContent.includes('old-stream-sensitive-preview'));
  assert.ok(h.element('scene-nodes').textContent.includes('new-stream-content'));
  const activeBeforeHide = h.fetches.length;
  await h.hide(); await h.time.tick(5000); assert.equal(h.fetches.length, activeBeforeHide, 'both observers stop polling while hidden');
  assert.equal(h.fetches.filter(item => item.active).length, 0);
});

test('idle pages, runtime metrics and replay preserve task card, path, scroll and detail identity', async t => {
  const stage = {stageId: 'stage-0', stageIndex: 0, stageType: 'echo', invocationId: 'call', phase: 'enter'};
  const page = activityPage('a', [activityEvent(1), activityEvent(2, stage)]);
  const pages = [page];
  const h = await harness({runtime: observedRuntime, activity: () => pages.shift() ||
    activityPage('a', [], {oldestSeq: 1, latestSeq: 2, nextCursor: 2})}); t.after(() => h.dispose());
  const cards = () => h.element('scene-nodes').querySelector('.execution-card');
  const card = cards(), lane = card.closest('.lane-cards'), path = h.element('task-paths').children[0];
  assert.ok(path);
  lane.scrollTop = 17;
  card.focus();
  await h.time.tick(700);
  assert.ok(cards() === card, 'an empty cursor page must preserve the card');
  assert.ok(h.document.activeElement === card);
  assert.ok(h.element('task-paths').children[0] === path);
  await h.time.tick(300);
  assert.ok(cards() === card, 'metadata must not reconstruct the task board');
  assert.equal(lane.scrollTop, 17);
  await card.click();
  const identity = h.element('task-detail').querySelector('.task-identity');
  identity.open = true;
  const summary = identity.querySelector('summary');
  summary.focus();
  await h.element('replay-latest').click();
  await paint(h);
  assert.ok(card.classList.contains('is-replaying'));
  assert.match(h.element('replay-status').textContent, /seq 2/);
  await paint(h, 50);
  assert.ok(!card.classList.contains('is-replaying'));
  assert.ok(h.element('task-detail').querySelector('.task-identity') === identity);
  assert.ok(h.document.activeElement === summary);
  assert.equal(identity.open, true);
  assert.ok(cards() === card && h.element('task-paths').children[0] === path);
  pages.push(activityPage('a', [activityEvent(3, {...stage, phase: 'output', frameId: 'result', preview: 'updated'})]));
  await h.element('activity-refresh').click(); await settle();
  assert.match(cards().textContent, /updated/);
  assert.match(h.element('task-detail').textContent, /updated/);
  assert.equal(h.element('task-detail').querySelector('.task-identity').open, true);
  assert.ok(h.document.activeElement === h.element('task-detail').querySelector('summary'));
});

test('client frame metrics cannot invalidate activity and changing views restores links from new activity', async t => {
  const pages = [activityPage('a', [activityEvent(1)])];
  let last = 1;
  const h = await harness({runtime: observedRuntime, activity: () => pages.shift() ||
    activityPage('a', [], {oldestSeq: 1, latestSeq: last, nextCursor: last})}); t.after(() => h.dispose());
  const socket = await connect(h);
  const card = h.element('scene-nodes').querySelector('.task-card');
  await socket.message({type: 'text', text: 'socket event'}); await settle();
  assert.ok(h.element('scene-nodes').querySelector('.task-card') === card);
  assert.equal(h.element('received-total').textContent, '1 frames');
  await h.element('debug-tab').click(); await settle();
  last = 2;
  pages.push(activityPage('a', [activityEvent(2, {stageId: 'stage-0', stageIndex: 0, stageType: 'echo', phase: 'enter'})]));
  await h.element('activity-refresh').click(); await settle();
  assert.equal(h.element('task-paths').children.length, 0);
  await h.element('workspace-tab').click(); await settle();
  assert.equal(h.element('task-paths').children.length, 1);
  const newCard = h.element('scene-nodes').querySelector('.execution-card');
  await h.window.emit('resize');
  assert.ok(h.element('scene-nodes').querySelector('.execution-card') === newCard);
  assert.equal(h.element('task-paths').children.length, 1);
});

test('empty gap pages update visible history and stage changes replace old lanes', async t => {
  const model = observedRuntime();
  const pages = [activityPage('a', [activityEvent(1), activityEvent(2, {
    stageId: 'stage-0', stageIndex: 0, stageType: 'echo', phase: 'enter'})])];
  const h = await harness({runtime: () => model, activity: () => pages.shift()}); t.after(() => h.dispose());
  assert.ok(h.element('scene-nodes').querySelector('.execution-card'));
  pages.push(activityPage('a', [], {oldestSeq: 5, latestSeq: 5, nextCursor: 5, gap: true, incomplete: true, lost: 2}));
  await h.element('activity-refresh').click(); await settle();
  assert.match(h.element('activity-gap').textContent, /丢失 2 条/);
  assert.match(h.element('scene-nodes').querySelector('.task-card').textContent, /记录不完整/);
  model.pipeline.stages = [{id: 'stage-0', index: 0, type: 'transcript-gate'}];
  await h.element('refresh-runtime').click(); await settle();
  assert.equal(h.element('scene-nodes').querySelectorAll('.execution-card').length, 0);
  assert.equal(h.element('task-paths').children.length, 0);
});

test('task inspection advances a 64-row window across unrelated activity and releases old details', async t => {
  const events = Array.from({length: 64}, (_, index) => activityEvent(index + 1, {preview: 'retained-' + (index + 1)}));
  const pages = [activityPage('x', events)];
  const h = await harness({runtime: observedRuntime, activity: () => pages.shift()}); t.after(() => h.dispose());
  const refresh = async events => {
    pages.push(activityPage('x', events));
    await h.element('activity-refresh').click(); await settle();
  };
  const cards = () => h.element('scene-nodes').querySelectorAll('.task-card');
  const list = () => h.element('task-detail').querySelector('.task-event-list');
  const selected = cards()[0];
  await selected.click();
  const initial = list(), second = initial.children[1];
  await refresh([activityEvent(65, {correlationId: 'other', preview: 'other task'})]);
  assert.ok(list() === initial && cards()[1] === selected);
  await refresh([activityEvent(66, {preview: 'latest here'})]);
  assert.equal(list().children.length, 64);
  assert.ok(list().children[0] === second);
  assert.equal(list().children[0].dataset.eventSeq, '2');
  assert.match(list().children[63].textContent, /latest here/);
  await refresh([activityEvent(67, {phase: 'session_settled', runId: '', outcome: 'drained'})]);
  assert.match(h.element('task-detail').textContent, /drained/);
  assert.ok(list().children[0] === second);
  await cards()[0].click();
  assert.equal(list().children.length, 1);
  assert.match(list().textContent, /other task/);
  assert.doesNotMatch(list().textContent, /latest here/);
  await h.element('overview-close').click();
  assert.ok(h.document.activeElement === cards()[0]);
  assert.equal(h.element('task-detail').children.length, 0);
});

test('dragging a scaled module preserves task identity and moves both structural and frame handoff links', async t => {
  const events = [activityEvent(1),
    activityEvent(2, {stageId: 'stage-0', stageIndex: 0, stageType: 'echo', invocationId: 'drag-invoke-0', phase: 'enter'}),
    activityEvent(3, {stageId: 'stage-0', stageIndex: 0, stageType: 'echo', invocationId: 'drag-invoke-0', phase: 'output', outcome: 'offered', frameId: 'drag-middle', preview: 'drag middle'}),
    activityEvent(4, {stageId: 'stage-1', stageIndex: 1, stageType: 'echo', invocationId: 'drag-invoke-1', phase: 'enter', frameId: 'drag-middle', preview: 'drag middle'}),
    activityEvent(5, {stageId: 'stage-1', stageIndex: 1, stageType: 'echo', invocationId: 'drag-invoke-1', phase: 'output', outcome: 'offered', frameId: 'drag-output', preview: 'drag result'}),
    activityEvent(6, {phase: 'transport_output_written', outcome: 'netty_write', frameId: 'drag-output', preview: 'drag result'}),
  ];
  let first = true;
  const h = await harness({runtime: observedRuntime, activity: url => {
    if (first) { first = false; return activityPage('drag-stream', events); }
    const after = Number(new URL(url, 'http://fixture').searchParams.get('after'));
    return activityPage('drag-stream', [], {oldestSeq: 1, latestSeq: 6, nextCursor: after});
  }}); t.after(() => h.dispose()); await settle();
  const world = h.element('scene-world'), viewport = h.element('scene-viewport');
  const transform = () => {
    const match = world.style.transform.match(/translate\(([-\d.]+)px,([-\d.]+)px\) scale\(([-\d.]+)\)/);
    assert.ok(match, 'world has a measurable browser transform'); return match.slice(1).map(Number);
  };
  const rect = (left, top, width, height) => ({left, top, x: left, y: top, width, height, right: left + width, bottom: top + height});
  // A deterministic browser-layout oracle: CSS positions and the actual world
  // transform produce measured screen rectangles. It does not calculate paths.
  h.document.measureElement = node => {
    const [panX, panY, scale] = transform();
    if (node === world) return rect(11 + panX, 19 + panY, parseFloat(world.style.width) * scale, parseFloat(world.style.height) * scale);
    const lane = node.closest('.task-lane');
    if (lane) {
      const isHeader = node.classList.contains('lane-heading');
      const card = node.classList.contains('task-card') || node.classList.contains('execution-card');
      const cardContainer = node.classList.contains('lane-cards');
      const inset = card ? 12 : 0, offset = card ? 80 + node.parentElement.children.indexOf(node) * 100 - node.parentElement.scrollTop : cardContainer ? 64 : 0;
      return rect(11 + panX + (parseFloat(lane.style.left) + inset) * scale,
        19 + panY + (parseFloat(lane.style.top) + offset) * scale,
        (parseFloat(lane.style.width) - 2 * inset) * scale, (isHeader ? 64 : cardContainer ? 420 : 90) * scale);
    }
    return rect(0, 0, node.clientWidth, node.clientHeight);
  };
  await h.element('overview-zoom-in').click(); await h.element('refresh-runtime').click(); await settle();
  const header = h.element('scene-nodes').querySelectorAll('.lane-heading').find(node => node.dataset.nodeId === 'stage-0');
  assert.ok(header); const lane = header.closest('.task-lane');
  const stageCard = h.element('scene-nodes').querySelectorAll('.execution-card').find(node => node.dataset.stageId === 'stage-0');
  stageCard.focus();
  const focusedKey = stageCard.dataset.focusKey;
  await h.element('refresh-runtime').click(); await settle();
  assert.equal(h.document.activeElement.dataset.focusKey, focusedKey, 'poll rendering preserves the focused task card');
  const structural = () => h.element('scene-paths').children.map(node => node.getAttribute('d'));
  const handoffs = () => new Map(h.element('task-paths').children.map(node => [node.dataset.eventSeq,
    {d: node.getAttribute('d'), taskKey: node.dataset.taskKey}]));
  const before = {x: parseFloat(lane.style.left), y: parseFloat(lane.style.top), transform: world.style.transform,
    structural: structural(), handoffs: handoffs()};
  const zoom = transform()[2]; assert.notEqual(zoom, 1);
  header.focus();
  await viewport.emit('pointerdown', {target: header.querySelector('.node-label'), button: 0, pointerId: 17, clientX: 300, clientY: 150});
  await viewport.emit('pointermove', {pointerId: 17, buttons: 1, clientX: 342, clientY: 171});
  await h.element('refresh-runtime').click(); await settle();
  assert.equal(h.element('scene-nodes').querySelectorAll('.lane-heading').find(node => node.dataset.nodeId === 'stage-0'), header,
    'an unchanged blueprint must not replace the captured drag handle');
  await viewport.emit('pointermove', {pointerId: 17, buttons: 1, clientX: 384, clientY: 192});
  await viewport.emit('pointerup', {pointerId: 17, clientX: 384, clientY: 192});
  await header.emit('click', {detail: 1, clientX: 384, clientY: 192}); // Compatibility click after pointer release.
  assert.equal(h.element('overview-details').hidden, true, 'a completed drag must not also open a detail panel');
  assert.ok(Math.abs(parseFloat(lane.style.left) - before.x - 84 / zoom) < 0.00001);
  assert.ok(Math.abs(parseFloat(lane.style.top) - before.y - 42 / zoom) < 0.00001);
  assert.equal(world.style.transform, before.transform, 'dragging a module must not pan or rescale the world');
  assert.equal(h.document.activeElement, header, 'polling during a drag must not steal handle focus');
  const after = structural(); assert.notEqual(after[0], before.structural[0]); assert.notEqual(after[1], before.structural[1]);
  assert.equal(after[2], before.structural[2], 'unrelated configuration links keep their endpoints');
  const movedHandoffs = handoffs();
  assert.deepEqual([...movedHandoffs.keys()], [...before.handoffs.keys()]);
  for (const seq of ['2', '4']) assert.notEqual(movedHandoffs.get(seq).d, before.handoffs.get(seq).d);
  assert.equal(movedHandoffs.get('6').d, before.handoffs.get('6').d);
  for (const [seq, value] of movedHandoffs) assert.equal(value.taskKey, before.handoffs.get(seq).taskKey,
    'visual movement must never reassign a frame handoff to another task');
  const settled = [lane.style.left, lane.style.top];
  await viewport.emit('pointerdown', {target: header, button: 0, pointerId: 18, clientX: 400, clientY: 220});
  await viewport.emit('pointercancel', {pointerId: 18});
  await viewport.emit('pointermove', {pointerId: 18, buttons: 1, clientX: 700, clientY: 440});
  assert.deepEqual([lane.style.left, lane.style.top], settled, 'canceled pointer ownership must stop moving the module');
  await h.element('refresh-runtime').click(); await settle();
  assert.deepEqual([lane.style.left, lane.style.top], settled, 'ordinary metadata refresh preserves the local layout');
  const cards = lane.querySelector('.lane-cards'); let prevented = false;
  await viewport.emit('wheel', {target: cards, deltaX: 0, deltaY: 40, preventDefault() { prevented = true; }});
  assert.equal(prevented, false, 'scrolling task contents must remain native rather than pan the board');
  assert.equal(world.style.transform, before.transform);
  await viewport.emit('pointerdown', {target: cards, button: 0, pointerId: 19, clientX: 300, clientY: 300});
  await viewport.emit('pointermove', {pointerId: 19, buttons: 1, clientX: 360, clientY: 340});
  await viewport.emit('pointerup', {pointerId: 19});
  assert.equal(world.style.transform, before.transform, 'interacting with task contents must not begin background panning');
  cards.scrollTop = 200; await viewport.emit('scroll', {target: cards}); await settle();
  assert.deepEqual([...handoffs().keys()], ['6'], 'an offscreen task card must not leave a link attached to an invisible item');
  cards.scrollTop = 0; await viewport.emit('scroll', {target: cards}); await settle();
  assert.deepEqual([...handoffs().keys()], ['2', '4', '6'], 'scrolling the real cards back restores their original frame handoffs');
});

test('energy barge-in interrupts local playback, throttles, and stays a client energy heuristic', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  // Start a recording and let the worklet attach.
  const recording = h.element('record').click(); await settle();
  h.captures[0].resolve(h.stream()); await recording; await settle();
  assert.equal(h.worklets.length, 1);
  const loud = () => h.worklets[0].port.emit('message', {data: new Float32Array(480).fill(0.5)});

  // Idle (nothing playing): energy never triggers an interrupt.
  await loud(); await loud(); await settle();
  assert.equal(socket.sent.filter(wire => payload(wire).type === 'interrupt').length, 0);

  // Simulate one queued reply (echo of PCM) so playbackSources is nonempty.
  await socket.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  assert.ok(h.contexts.some(context => context.nodes.some(node => node.started)), 'reply must be playing');

  // Two loud chunks cross the sustained-energy threshold: interrupt sent, playback stopped.
  const before = socket.sent.length;
  await loud(); await loud(); await settle();
  const interrupts = socket.sent.filter(wire => payload(wire).type === 'interrupt');
  assert.equal(interrupts.length, 1, 'sustained loud energy must interrupt once');
  assert.ok(h.contexts.some(context => context.nodes.some(node => node.stopped)), 'local playback must stop');
  assert.equal(h.worklets.length, 1, 'the active recording continues for the new turn');

  const count = h.contexts.length;
  await playChunk(socket);
  assert.equal(h.contexts.length, count, 'barge-in must silence in-flight audio');
  await socket.message(interrupts[0]);

  // Cooldown window: repeated bursts within 1500 ms must not retrigger.
  await socket.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  await loud(); await loud(); await settle();
  assert.equal(socket.sent.filter(wire => payload(wire).type === 'interrupt').length, 1);

  // After the cooldown elapses (fake clock), a new burst interrupts again.
  await h.time.tick(1600);
  await socket.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  await loud(); await loud(); await settle();
  assert.equal(socket.sent.filter(wire => payload(wire).type === 'interrupt').length, 2);

  await socket.message(socket.sent.at(-1));
  // Quiet energy never accumulates.
  const sent = socket.sent.length;
  await h.worklets[0].port.emit('message', {data: new Float32Array(480).fill(0.01)});
  await settle();
  assert.equal(socket.sent.length, sent);

  // The toggle disables the heuristic; the manual button keeps working.
  await h.element('barge-in').click(); await settle();
  assert.equal(h.element('barge-in').getAttribute('aria-pressed'), 'false');
  await socket.message({type: 'audio', sampleRate: 16000, channels: 1, data: Buffer.alloc(320).toString('base64')});
  await loud(); await loud(); await settle();
  assert.equal(socket.sent.filter(wire => payload(wire).type === 'interrupt').length, 2, 'disabled heuristic must not fire');
  await h.element('barge-in').click(); await settle();
  assert.equal(h.element('barge-in').getAttribute('aria-pressed'), 'true');

  // Sending the recording still produces a valid audio frame afterwards.
  await h.worklets[0].port.emit('message', {data: new Float32Array(480).fill(0.2)});
  await h.element('record').click(); await settle();
  const frames = socket.sent.map(payload);
  assert.ok(frames.some(frame => frame.type === 'audio'), 'recording must still send after barge-in');
});

async function unobservedClient(t) {
  const h = await harness({delayFetch: true});
  t.after(() => h.dispose());
  const socket = await connect(h);
  await mode(h, 'text');
  await respond(runtimeReads(h).at(-1), null, 403);
  assert.equal(h.element('runtime-status').textContent, '需要访问令牌');
  return {h, socket, count: () => Number(h.element('pending-count').textContent)};
}

test('correlations expire at their own deadline without messages or metadata polling', async t => {
  const {h, socket, count} = await unobservedClient(t);
  await submit(h, 'older');
  await h.time.tick(200);
  await submit(h, 'newer');
  await h.hide();
  const prior = h.fetches.length;
  const sent = socket.sent.length;
  await h.time.tick(59799);
  assert.equal(count(), 2);
  await h.time.tick(1);
  assert.equal(count(), 1);
  await h.time.tick(200);
  assert.equal(count(), 0);
  assert.equal(h.fetches.length, prior);
  assert.equal(socket.sent.length, sent);
  assert.equal(socket.readyState, 1);
});

test('a reply at expiry cannot report RTT when the callback is delayed', async t => {
  const {h, socket, count} = await unobservedClient(t);
  await submit(h, 'delayed');
  const request = socket.sent.find(wire => payload(wire).type === 'text');
  h.time.now += 60000;
  await socket.message({...request, frame: {type: 'text', text: 'arrived at the cutoff'}});
  assert.equal(count(), 0);
  assert.ok(h.element('first-response').textContent.includes('—'));
  assert.ok(h.element('feed').textContent.includes('arrived at the cutoff'));
});

test('manual disconnect clears displayed correlations even when observation is offline', async t => {
  const {h, count} = await unobservedClient(t);
  await submit(h, 'unanswered');
  assert.equal(count(), 1);
  await h.element('connect').click();
  assert.equal(count(), 0);
  assert.equal(h.element('session-duration').textContent, '—');
});

test('one pending timer follows the oldest entry across replies, interruption, reconnect and pagehide', async t => {
  const {h, socket, count} = await unobservedClient(t);
  const longTimers = () => [...h.time.timers.values()].filter(timer => timer.at >= 60000);
  await submit(h, 'first');
  const oldest = socket.sent.find(wire => payload(wire).type === 'text');
  await h.time.tick(25);
  for (let i = 0; i < 32; i++) await submit(h, 'additional ' + i);
  assert.equal(count(), 33);
  assert.deepEqual(longTimers().map(timer => timer.at), [60000]);
  const stale = longTimers()[0].callback;
  await socket.message({...oldest, frame: {type: 'text', text: 'first reply'}});
  assert.equal(count(), 32);
  assert.deepEqual(longTimers().map(timer => timer.at), [60025]);
  await h.element('interrupt').click();
  assert.equal(count(), 0);
  assert.equal(longTimers().length, 0);
  await submit(h, 'before reconnect');
  await h.element('connect').click();
  assert.equal(longTimers().length, 0);
  await connect(h);
  await h.time.tick(20);
  await submit(h, 'replacement');
  stale();
  assert.equal(count(), 1);
  assert.deepEqual(longTimers().map(timer => timer.at), [60045]);
  await h.window.emit('pagehide');
  assert.equal(count(), 0);
  assert.equal(longTimers().length, 0);
});

test('expiry follows FIFO eviction and the last reply releases its timer immediately', async t => {
  const {h, socket, count} = await unobservedClient(t);
  await submit(h, 'evicted');
  const oldest = socket.sent.find(wire => payload(wire).type === 'text');
  await h.time.tick(10);
  for (let i = 0; i < 64; i++) await submit(h, 'queued ' + i);
  await socket.message({...oldest, frame: {type: 'text', text: 'late reply'}});
  assert.equal(count(), 64);
  assert.ok(h.element('first-response').textContent.includes('—'));
  assert.deepEqual([...h.time.timers.values()].filter(timer => timer.at >= 60000).map(timer => timer.at), [60010]);
  await h.time.tick(59990);
  assert.equal(count(), 64);
  await h.time.tick(10);
  assert.equal(count(), 0);
  await submit(h, 'last');
  const last = socket.sent.filter(wire => payload(wire).type === 'text').at(-1);
  await h.time.tick(17);
  await socket.message({...last, frame: {type: 'text', text: 'reply'}});
  assert.equal(count(), 0);
  assert.equal(parseFloat(h.element('first-response').textContent), 17);
  assert.ok(![...h.time.timers.values()].some(timer => timer.at === 120010));
});

test('a visible pending count expires even when every metadata retry times out', async t => {
  const {h, socket, count} = await unobservedClient(t);
  await submit(h, 'visible');
  const previous = runtimeReads(h).length;
  assert.equal(count(), 1);
  await h.time.tick(62000);
  assert.ok(runtimeReads(h).length > previous);
  assert.equal(h.document.hidden, false);
  assert.equal(socket.readyState, 1);
  assert.equal(count(), 0);
});

test('a silent final drain releases playback and resets controls without replay after 120 seconds', async t => {
  const h = await harness({delayFetch: true}); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  await h.time.tick(119999);
  assert.equal(socket.readyState, 1);
  await playChunk(socket);
  assert.equal(h.contexts[0].state, 'running');
  await h.time.tick(1);
  assert.equal(socket.readyState, 3);
  assert.equal(h.contexts[0].state, 'closed');
  assert.equal(h.element('observe-activity').disabled, false);
  assert.match(h.element('status').textContent, /排空超时/);
  const replacement = await connect(h);
  assert.deepEqual(replacement.sent.map(payload).map(frame => frame.type), ['start']);
  assert.equal(h.element('finish').disabled, false);
});

test('a known longer server drain gets grace and the browser deadline is fixed at send', async t => {
  const data = runtime();
  data.config.drainTimeoutSeconds = 150;
  const h = await harness({runtime: () => data}); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  data.config.drainTimeoutSeconds = 600;
  await h.time.tick(164999);
  assert.equal(socket.readyState, 1);
  await socket.message({type: 'text', text: 'still sending'});
  await h.time.tick(1);
  assert.equal(socket.readyState, 3);
  assert.equal(socket.sent.filter(w => payload(w).type === 'end').length, 1);
});

test('only a specific END rejection retires the drain wait, a retry gets an independent clock', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  const original = [...h.time.timers.values()].find(timer => timer.at === 120000);
  assert.ok(original);
  await h.time.tick(1000);
  await socket.message({type: 'error', code: 'overloaded', message: 'Session input queue is full or closed'});
  assert.ok([...h.time.timers.values()].includes(original));
  await socket.message({type: 'error', code: 'overloaded', message: 'Session input queue is full or closed; retry end after draining'});
  assert.ok(![...h.time.timers.values()].includes(original));
  await h.element('finish').click();
  await h.time.tick(119999);
  original.callback();
  assert.equal(socket.readyState, 1);
  await h.time.tick(1);
  assert.equal(socket.readyState, 3);
});

test('a delayed timer cannot admit a late drain rejection or audio', async t => {
  for (const frame of [{type: 'error', code: 'overloaded', message: 'retry end after draining'},
    {type: 'audio', data: 'AAA=', channels: 1, sampleRate: 24000}]) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    await h.element('finish').click();
    h.time.now += 120000;
    await socket.message(frame);
    assert.equal(socket.readyState, 3);
    assert.equal(h.contexts.length, 0);
    assert.match(h.element('status').textContent, /排空超时/);
  }
});

test('a completed drain and pagehide invalidate already selected timer callbacks', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const first = await connect(h);
  const alarm = () => [...h.time.timers.values()].find(timer => timer.at === h.time.now + 120000);
  await h.element('finish').click();
  const prior = alarm();
  assert.ok(prior);
  await first.close();
  assert.equal(alarm(), undefined);
  const retry = await connect(h);
  h.time.now += 120001;
  prior.callback();
  assert.equal(retry.readyState, 1);
  await h.element('finish').click();
  const current = alarm();
  assert.ok(current);
  await h.window.emit('pagehide');
  h.time.now += 120001;
  current.callback();
  assert.equal(alarm(), undefined);
  assert.doesNotMatch(h.element('status').textContent, /排空超时/);
});

test('a late send cannot bypass an expired interrupt deadline', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('interrupt').click();
  h.time.now += 15000;
  await submit(h, 'late content');
  assert.equal(socket.readyState, 3);
  assert.deepEqual(socket.sent.map(payload).map(f => f.type), ['start', 'interrupt']);
  assert.equal(h.element('message').value, 'late content');
});

test('local refusal of END cannot start a final drain', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  socket.bufferedAmount = 2 * 1024 * 1024;
  await h.element('finish').click();
  assert.equal(h.element('finish').disabled, false);
  assert.equal([...h.time.timers.values()].filter(timer => timer.at === 120000).length, 0);
  await h.time.tick(120001);
  assert.equal(socket.readyState, 1);
  assert.deepEqual(socket.sent.map(payload).map(f => f.type), ['start']);
});

for (const native of [true, false]) {
  test('media encoding preserves padding, byte boundaries and fallback support, native=' + native, async t => {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h); await mode(h, 'image');
    let calls = 0;
    class Bytes extends Uint8Array {}
    Bytes.prototype.toBase64 = native ? function () {
      calls++;
      return Buffer.from(this).toString('base64');
    } : undefined;
    h.sandbox.Uint8Array = Bytes;
    const lengths = [1, 2, 3, 255, 256, 8191, 8192, 8193, 599998, 599999, 600000];
    for (const size of lengths) {
      const bytes = Uint8Array.from({length: size}, (_, i) => i * 173 + size);
      h.element('file').files = [{size, type: 'image/webp', arrayBuffer: async () => bytes.buffer}];
      const before = socket.sent.length;
      await h.element('file').emit('change');
      assert.equal(socket.sent.length, before + 2);
      const image = payload(socket.sent.at(-2));
      assert.equal(image.type, 'image');
      assert.equal(image.mimeType, 'image/webp');
      assert.equal(image.data, Buffer.from(bytes).toString('base64'));
      assert.equal(payload(socket.sent.at(-1)).type, 'turn_end');
    }
    assert.equal(calls, native ? lengths.length : 0);
    const before = socket.sent.length;
    h.element('file').files = [{size: 600001, type: 'image/png', arrayBuffer: async () => new ArrayBuffer(1)}];
    await h.element('file').emit('change');
    assert.equal(socket.sent.length, before);
    assert.equal(calls, native ? lengths.length : 0);
  });
}

async function microphone(t, rate) {
  const h = await harness({captureRate: rate}); t.after(() => h.dispose());
  const socket = await connect(h); await mode(h, 'audio');
  const pending = h.element('record').click(); await settle();
  const media = h.stream(); h.captures[0].resolve(media); await pending;
  let Processor;
  const posted = [], transfers = [];
  class AudioWorkletProcessor {
    constructor() {
      this.port = {postMessage(value, transfer = []) {
        posted.push(structuredClone(value, {transfer}));
        transfers.push(transfer.length === 1 && value.byteLength === 0);
      }};
    }
  }
  vm.runInNewContext(await h.blobs[0].text(), {
    AudioWorkletProcessor, sampleRate: rate,
    registerProcessor(name, implementation) {
      assert.equal(name, 'ominicat-capture');
      Processor = implementation;
    }
  });
  const node = h.worklets[0], producer = new Processor(node.config);
  return {h, socket, node, producer, media, posted, transfers};
}

test('the worklet caps queued input while the entire receiver and its timer are stalled', async t => {
  const rate = 44100;
  const {h, socket, node, producer, posted, transfers, media} = await microphone(t, rate);
  const source = new Float32Array(128).fill(0.25);
  assert.equal(producer.process([[]]), true);
  for (let i = 0; i < 8000; ++i) producer.process([[source]]);
  assert.equal(posted.reduce((n, block) => n + block.length, 0), rate * 15);
  assert.equal(posted.length, Math.ceil(rate * 15 / 128));
  assert.equal(posted.at(-1).length, (rate * 15) % 128);
  assert.equal(producer.process([[source]]), false);
  assert.ok(transfers.every(Boolean));
  assert.equal(source.length, 128, 'worklet must leave Web Audio input attached');
  assert.equal(socket.sent.length, 1);
  const receive = node.port.onmessage;
  for (const data of posted) receive({data});
  assert.equal(node.port.closed, true);
  assert.equal(media.track.readyState, 'ended');
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'audio', 'turn_end']);
  const pcm = Buffer.from(payload(socket.sent[1]).data, 'base64');
  assert.equal(pcm.length, 480000);
  assert.ok(pcm.equals(Buffer.alloc(pcm.length, Buffer.from([0, 32]))));
  receive({data: source});
  await h.time.tick(15001);
  assert.equal(socket.sent.length, 3, 'late blocks or the old timer sent a second utterance');
});

test('cancelled recording and stale timer cannot append to a replacement capture', async t => {
  const {h, socket, node, media} = await microphone(t, 48000);
  const old = node.port.onmessage;
  old({data: new Float32Array(128).fill(0.75)});
  await h.time.tick(1000);
  await h.element('interrupt').click();
  await socket.message(socket.sent.at(-1));
  assert.equal(media.track.readyState, 'ended');
  assert.equal(node.port.closed, true);
  const pending = h.element('record').click(); await settle();
  h.captures[1].resolve(h.stream()); await pending;
  old({data: new Float32Array(128).fill(0.5)});
  h.worklets[1].port.onmessage({data: new Float32Array(60).fill(-1)});
  await h.time.tick(14001);
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'interrupt']);
  await h.time.tick(1000);
  assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'interrupt', 'audio', 'turn_end']);
  assert.ok(Buffer.from(payload(socket.sent[2]).data, 'base64').equals(Buffer.alloc(40, Buffer.from([0, 128]))));
});

test('invalid worklet blocks stop capture without queuing or publishing their contents', async t => {
  const {socket, node, producer, media, posted} = await microphone(t, 48000);
  assert.equal(producer.process([[new Float32Array(4097)]]), false);
  assert.deepEqual(posted, [null]);
  node.port.onmessage({data: posted[0]});
  assert.equal(media.track.readyState, 'ended');
  assert.equal(socket.sent.length, 1);
});

function referencePcm(data, rate) {
  const count = Math.floor(data.length * 16000 / rate);
  const pcm = Buffer.alloc(2 * count);
  for (let n = 0; n < count; ++n) {
    const begin = Math.floor(n * rate / 16000);
    const end = Math.min(data.length, Math.max(begin + 1, Math.floor((n + 1) * rate / 16000)));
    let sum = 0;
    for (let i = begin; i < end; ++i) sum += data[i];
    const mean = Math.max(-1, Math.min(1, sum / (end - begin)));
    pcm.writeInt16LE(Math.round(mean * (mean < 0 ? 32768 : 32767)), 2 * n);
  }
  return pcm;
}

for (const rate of [8000, 11025, 16000, 22050, 44100, 48000, 96000, 192000]) {
  test('recording matches whole-buffer averaging across uneven blocks at ' + rate, async t => {
    const {h, socket, node, producer, posted} = await microphone(t, rate);
    const input = Float32Array.from({length: rate + 237}, (_, i) => ((i * 389) % 499 - 249) / 175);
    const sizes = [1, 3, 4096, 127, 19, 128, 4095, 2];
    let index = 0;
    for (let start = 0; start < input.length; index++) {
      const section = input.subarray(start, start + sizes[index % sizes.length]);
      assert.equal(producer.process([[section]]), true);
      node.port.onmessage({data: posted.at(-1)});
      start += section.length;
    }
    assert.equal(h.element('capture-time').textContent, '00:01');
    await h.element('record').click();
    assert.deepEqual(socket.sent.map(payload).map(frame => frame.type), ['start', 'audio', 'turn_end']);
    const actual = Buffer.from(payload(socket.sent[1]).data, 'base64');
    assert.ok(actual.equals(referencePcm(input, rate)), 'PCM bytes differ at ' + rate);
  });
}


test('a late close or socket error cannot erase an expired browser deadline', async t => {
  for (const [phase, budget, reason] of [
    ['handshake', 15000, /连接超时/], ['interrupt', 15000, /中断确认超时/], ['finish', 120000, /排空超时/]
  ]) {
    for (const event of ['close', 'error']) {
      const h = await harness({delayFetch: true}); t.after(() => h.dispose());
      if (phase === 'handshake') {
        await h.element('debug-tab').click(); await h.element('connect').click();
      } else {
        await connect(h);
        await h.element(phase).click();
      }
      const first = h.sockets[0];
      h.time.now += budget; // Advance the monotonic clock without firing timers.
      if (event === 'close') await first.close();
      else await first.emit('error');
      assert.match(h.element('status').textContent, reason, phase + ' ' + event);
      assert.equal(first.readyState, 3);
      const replacement = await connect(h);
      await first.emit('close', {code: 1000});
      assert.deepEqual(replacement.sent.map(payload).map(f => f.type), ['start']);
      assert.equal(replacement.readyState, 1);
    }
  }
});

test('the interrupt expires first when an END and its acknowledgement are both overdue', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('interrupt').click();
  await h.element('finish').click();
  h.time.now += 120000;
  await socket.message({type: 'end'});
  assert.match(h.element('status').textContent, /中断确认超时/);
  assert.equal(socket.readyState, 3);
});

test('one socket alarm moves to the original END deadline when an interrupt is acknowledged', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('interrupt').click();
  const interrupt = socket.sent.at(-1);
  const alarmAt = at => [...h.time.timers.values()].find(timer => timer.at === at);
  const old = alarmAt(15000);
  assert.ok(old);
  await h.time.tick(500);
  await h.element('finish').click();
  assert.equal(alarmAt(120500), undefined);
  assert.equal(alarmAt(15000), old);
  await h.time.tick(1000);
  await socket.message(interrupt);
  assert.equal(alarmAt(15000), undefined);
  assert.ok(alarmAt(120500));
  await h.time.tick(118999);
  old.callback();
  assert.equal(socket.readyState, 1);
  await h.time.tick(1);
  assert.match(h.element('status').textContent, /排空超时/);
  assert.equal(socket.readyState, 3);
});

test('a prompt close still wins just before the drain expires', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  const old = [...h.time.timers.values()].find(timer => timer.at === 120000);
  h.time.now += 119999;
  await socket.close();
  h.time.now++;
  old.callback();
  assert.match(h.element('status').textContent, /连接关闭 · 1000/);
});

test('expiry during packet preparation or between writes prevents the next send', async t => {
  for (const step of ['preparation', 'boundary']) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    await h.element('interrupt').click();
    h.time.now += 14999;
    if (step === 'preparation') {
      Object.defineProperty(socket, 'bufferedAmount', {get() { h.time.now++; return 0; }});
    } else {
      const send = socket.send.bind(socket);
      socket.send = data => { send(data); h.time.now++; };
    }
    await submit(h, 'do not retry');
    const expected = ['start', 'interrupt'];
    if (step === 'boundary') expected.push('text');
    assert.deepEqual(socket.sent.map(payload).map(f => f.type), expected);
    assert.match(h.element('status').textContent, /中断确认超时/);
    assert.equal(h.element('sent-total').textContent, expected.length + ' frames');
    assert.equal(h.element('message').value, 'do not retry');
    assert.equal(socket.readyState, 3);
    const replacement = await connect(h);
    assert.deepEqual(replacement.sent.map(payload).map(f => f.type), ['start']);
  }
});

test('finishing keeps scheduled audio until the final source ends on a clean drain', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await socket.message(timedPcm(0, 480));
  const context = h.contexts[0], first = context.nodes[0];
  await h.element('finish').click();
  assert.equal(context.state, 'running', 'END cut off already scheduled PCM');
  await socket.message(timedPcm(480, 480));
  await socket.message({type: 'end'});
  await socket.close();
  assert.equal(context.state, 'running', 'clean close cut off the reply');
  assert.equal(h.element('observe-activity').disabled, false);
  assert.equal(context.nodes.length, 2);
  assert.ok(Math.abs(context.nodes[1].when - first.when - 0.02) < 1e-9);
  first.onended();
  assert.equal(context.state, 'running');
  context.nodes[1].onended();
  assert.equal(context.state, 'closed');
  assert.ok(context.nodes.every(node => node.disconnected && !node.stopped));
  assert.equal([...h.time.timers.values()].filter(timer => timer.at >= 1040 && timer.at <= 1051).length, 0);
});

test('final audio received during drain is bounded even when ended events never arrive', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  for (let i = 0; i < 20; i++) await socket.message(timedPcm(i * 480, 480));
  const context = h.contexts[0];
  assert.equal(context.nodes.length, 16);
  await socket.close();
  assert.equal(context.nodes.length, 17);
  assert.equal(context.state, 'running');
  const duration = context.nodes[16].when + context.nodes[16].buffer.duration;
  await h.time.tick(Math.ceil(duration * 1000) + 999);
  assert.equal(context.state, 'running');
  await h.time.tick(2);
  assert.equal(context.state, 'closed');
  assert.ok(context.nodes.every(node => node.stopped && node.disconnected));
});

test('closing playback cannot carry across reconnect, mute, suspension, exit or visibility loss', async t => {
  for (const cancel of ['connect', 'sound', 'suspend', 'overview', 'hide', 'pagehide']) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    await h.element('finish').click();
    await socket.message(timedPcm(0, 480));
    const owner = h.contexts[0], ended = owner.nodes[0].onended;
    await socket.close();
    assert.equal(owner.state, 'running');
    const alarm = [...h.time.timers.values()].find(timer => timer.at === Math.ceil(owner.nodes[0].when * 1000) + 1020);
    assert.ok(alarm);
    switch (cancel) {
      case 'connect': {
        const next = await connect(h);
        assert.equal(owner.state, 'closed');
        await socket.message(timedPcm(480, 480));
        await next.message(timedPcm(0, 480));
        const fresh = h.contexts[1];
        assert.equal(fresh.nodes.length, 1);
        alarm.callback(); ended();
        assert.equal(fresh.state, 'running');
        break;
      }
      case 'sound': await h.element('sound').click(); break;
      case 'suspend': owner.state = 'suspended'; owner.onstatechange(); break;
      case 'overview': await h.element('workspace-tab').click(); break;
      case 'hide': h.document.hidden = true; await h.document.emit('visibilitychange'); break;
      case 'pagehide': await h.window.emit('pagehide'); break;
    }
    assert.equal(owner.state, 'closed', cancel);
    assert.ok(![...h.time.timers.values()].includes(alarm));
  }
});

test('only an explicitly requested clean drain can finish playing previously scheduled sound', async t => {
  for (const reason of ['unsolicited', 'failure', 'unclean', 'manual', 'rejected']) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    if (reason !== 'unsolicited') await h.element('finish').click();
    if (reason === 'rejected') await socket.message({type: 'error', code: 'overloaded', message: 'retry end after draining'});
    await socket.message(timedPcm(0, 480));
    if (reason === 'manual') await h.element('connect').click();
    else await socket.close(reason === 'failure' ? 1011 : 1000, reason !== 'unclean');
    assert.equal(h.contexts[0].state, 'closed', reason);
    assert.ok(h.contexts[0].nodes[0].stopped);
  }
});

test('a suspended context cannot start playing after the socket has closed', async t => {
  const resume = deferred(), h = await harness({resume}); t.after(() => h.dispose());
  const socket = await connect(h);
  await h.element('finish').click();
  await socket.message(timedPcm(0, 480));
  const context = h.contexts[0];
  await socket.close();
  assert.equal(context.state, 'closed');
  resume.resolve(); await settle();
  assert.equal(context.nodes.length, 0);
});

test('PCM scheduling precedes the log layout read and a rejected frame remains visible', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  const feed = h.element('feed'), starts = [];
  Object.defineProperty(feed, 'scrollHeight', {get() {
    starts.push(h.contexts.at(-1)?.nodes.filter(n => n.started).length || 0);
    return this.children.length * 24;
  }});
  await playChunk(socket);
  await paint(h);
  assert.ok(starts.length > 0);
  assert.equal(starts[0], 1, 'layout preceded scheduling');
  assert.match(feed.lastChild.textContent, /audio/);
  const count = feed.children.length;
  await socket.message({type: 'audio', data: 'AQ==', sampleRate: 24000, channels: 1});
  assert.equal(feed.children.length, count + 2);
  assert.match(feed.children[count].textContent, /audio/);
  assert.match(feed.lastChild.textContent, /采样边界/);
  assert.equal(h.contexts[0].nodes.length, 1);
});

test('both recent event lists retain unchanged rows in order and retire the sixth', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const lists = ['node-recent', 'overview-recent'].map(h.element);
  const initial = lists.map(list => list.textContent);
  const socket = await connect(h);
  const entry = i => socket.message({type: 'text', text: 'message-' + i});
  for (let i = 0; i < 5; i++) await entry(i);
  const prior = lists.map(list => [...list.children]);
  await entry(5);
  lists.forEach((list, n) => {
    assert.equal(list.children.length, 5);
    for (let i = 0; i < 5; i++) {
      assert.ok(list.children[i].textContent.includes('message-' + (5 - i)));
      if (i) assert.ok(list.children[i] === prior[n][i - 1], 'stable recent row');
    }
  });
  await h.element('clear').click();
  for (const [i, list] of lists.entries()) {
    assert.equal(list.textContent, '尚无客户端事件');
    assert.equal(initial[i], list.textContent);
  }
  await entry(6);
  for (const list of lists) {
    assert.equal(list.children.length, 1);
    assert.ok(list.firstChild.textContent.includes('message-6'));
  }
});


test('one visible layout read follows a full log burst and clearing supersedes a pending scroll', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await paint(h);
  const feed = h.element('feed');
  let reads = 0;
  Object.defineProperty(feed, 'scrollHeight', {get() { reads++; return this.children.length * 24; }});
  for (let i = 0; i < 250; i++) await socket.message({type: 'text', text: 'row-' + i});
  assert.equal(reads, 0);
  assert.equal(feed.children.length, 80);
  assert.match(feed.lastChild.textContent, /row-249/);
  assert.equal(h.element('received-total').textContent, '250 frames');
  assert.equal(h.time.frames.size, 1);
  await paint(h, 3);
  assert.equal(reads, 1);
  assert.equal(feed.scrollTop, 80 * 24);
  await socket.message({type: 'text', text: 'will clear'});
  await h.element('clear').click();
  await paint(h);
  assert.equal(reads, 1);
  assert.equal(feed.children.length, 0);
});

test('hidden and overview events scroll only when the timeline is visible, including reduced motion', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  h.motion.matches = true; await h.motion.emit('change');
  const feed = h.element('feed');
  let reads = 0;
  Object.defineProperty(feed, 'scrollHeight', {get() { return ++reads; }});
  await socket.message({type: 'text', text: 'before hide'});
  const stale = [...h.time.frames.values()][0];
  assert.equal(reads, 0);
  await h.hide();
  await socket.message({type: 'text', text: 'background'});
  assert.equal(h.time.frames.size, 0);
  h.document.hidden = false; h.document.visibilityState = 'visible'; await h.document.emit('visibilitychange');
  stale(h.time.now);
  assert.equal(reads, 0);
  await paint(h);
  assert.equal(reads, 1);
  assert.equal(h.time.frames.size, 0);
  await h.element('workspace-tab').click();
  await socket.message({type: 'text', text: 'overview'});
  await paint(h);
  assert.equal(reads, 1);
  await h.element('debug-tab').click();
  await paint(h);
  assert.equal(reads, 2);
  assert.match(feed.lastChild.textContent, /overview/);
  await socket.message({type: 'text', text: 'retired'});
  await h.window.emit('pagehide');
  assert.equal(h.time.frames.size, 0);
  assert.equal(reads, 2);
});

test('a timed reply gets a single 8 ms lead and a late packet does not add a second one', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await socket.message(timedPcm(0, 480));
  const context = h.contexts[0];
  assert.equal(context.nodes[0].when, 0.008);
  await h.time.tick(26);
  await socket.message(timedPcm(480, 480));
  assert.equal(context.nodes[1].when, 0.028);
  await h.time.tick(40);
  await socket.message(timedPcm(960, 480));
  assert.equal(context.nodes[2].when, 0.066);
  await socket.message({type: 'turn_end'});
  await socket.message(timedPcm(1440, 480));
  assert.ok(Math.abs(context.nodes[3].when - 0.086) < 1e-9, 'do not pad queued turns');
  await socket.message({type: 'turn_end'});
  await h.time.tick(1000);
  await socket.message(timedPcm(1920, 480));
  assert.ok(Math.abs(context.nodes[4].when - 1.074) < 1e-9);
});

test('positioned media can still fill 15 seconds during the lead but cannot exceed it', async t => {
  for (const elapsed of [0, 7, 8]) {
    const h = await harness(); t.after(() => h.dispose());
    const socket = await connect(h);
    await socket.message(timedPcm(0, 480));
    const context = h.contexts[0];
    assert.equal(context.nodes[0].when, 0.008);
    await h.time.tick(elapsed);
    for (let i = 0; i < 14; i++) await socket.message(timedPcm(480 + i * 24000, 24000));
    await socket.message(timedPcm(336480, 23520));
    assert.equal(context.state, 'running');
    await socket.message(timedPcm(360000, 1));
    assert.equal(context.state, 'closed');
  }
});

test('untimed PCM is immediate and interrupt clears a lead before the next generation', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  await playChunk(socket);
  assert.equal(h.contexts[0].nodes[0].when, 0);
  await h.element('interrupt').click();
  await socket.message(socket.sent.at(-1));
  await socket.message(timedPcm(0, 480));
  const original = h.contexts[1].nodes[0];
  assert.equal(original.when, 0.008);
  await h.time.tick(4);
  await h.element('interrupt').click();
  assert.ok(original.stopped);
  await socket.message(socket.sent.at(-1));
  await socket.message(timedPcm(480, 480));
  assert.equal(h.contexts[2].nodes[0].when, 0.012);
});

for (const native of [true, false]) {
  test('incoming PCM decodes each packet once and respects byte offsets, native=' + native, async t => {
    const resume = deferred();
    const h = await harness({resume}); t.after(() => h.dispose());
    const socket = await connect(h);
    let encoded = 0, strings = 0;
    class Bytes extends Uint8Array {}
    Bytes.fromBase64 = native ? text => {
      encoded++;
      const bytes = Buffer.from(text, 'base64');
      const padded = new Uint8Array(bytes.length + 3).fill(42);
      padded.set(bytes, 1);
      return padded.subarray(1, 1 + bytes.length);
    } : undefined;
    h.sandbox.Uint8Array = Bytes;
    h.sandbox.atob = text => {
      strings++;
      return Buffer.from(text, 'base64').toString('binary');
    };
    const values = [-32768, -256, -1, 0, 1, 255, 256, 32767];
    for (let i = 0; i < 101; i++) {
      const data = Buffer.alloc(6);
      for (let c = 0; c < 3; c++) data.writeInt16LE(values[(3 * i + c) % values.length], 2 * c);
      await socket.message({...timedPcm(i, 1, {channels: 3}), data: data.toString('base64')});
    }
    const context = h.contexts[0];
    context.state = 'running'; resume.resolve(); await settle();
    assert.equal(context.nodes.length, 2);
    let pos = 0;
    for (const node of context.nodes) {
      const b = node.buffer;
      for (let i = 0; i < b.getChannelData(0).length; i++, pos++) {
        for (let c = 0; c < 3; c++) {
          assert.equal(b.getChannelData(c)[i], values[(3 * pos + c) % values.length] / 32768);
        }
      }
    }
    assert.equal(pos, 101);
    assert.equal(encoded, native ? 101 : 0);
    assert.equal(strings, native ? 0 : 101);
  });
}

test('PCM decoder rejects invalid or incomplete packets before playback and recovers', async t => {
  const h = await harness(); t.after(() => h.dispose());
  const socket = await connect(h);
  let calls = 0;
  class Bytes extends Uint8Array {
    static fromBase64(text) {
      calls++;
      if (text === 'invalid') throw new SyntaxError('bad packet');
      return Uint8Array.from(Buffer.from(text, 'base64'));
    }
  }
  h.sandbox.Uint8Array = Bytes;
  for (const data of ['invalid', '', 'AQ==', 'AQI=', 'AQID']) {
    await socket.message({...timedPcm(0, 1, {channels: 2}), data});
  }
  assert.equal(h.contexts.length, 0);
  await socket.message(timedPcm(0, 1, {channels: 2}));
  assert.equal(calls, 6);
  assert.equal(h.contexts[0].nodes.length, 1);
});
