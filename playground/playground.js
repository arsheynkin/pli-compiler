// The PL/I playground: compiles and runs PL/I in the browser with plic under CheerpJ.
//
// plic.jar is the ordinary compiler. playground.jar holds pli.playground.Launcher, which
// loads the compiler afresh for each run and connects standard input to this page. Input
// lines, end of input and Stop all reach Java as small files in CheerpJ's in-memory /str/
// file system, which the launcher watches (see Launcher.java for why).
//
// CheerpJ runs in a frame (runner.html), which also shows the output. CheerpJ keeps memory
// for the classes of every program it has run, so after RECYCLE_AFTER runs the frame is
// replaced by a new one.
'use strict';

const $ = id => document.getElementById(id);
const source = $('source'), gutter = $('gutter'), host = $('runner-host');
const runBtn = $('run'), stopBtn = $('stop'), shareBtn = $('share'), examples = $('examples');
const input = $('input'), sendBtn = $('send'), eofBtn = $('eof'), status = $('status');
const params = new URLSearchParams(location.search);
const STORE = 'plic-playground-source';

const RECYCLE_AFTER = 20;
// CheerpJ's /app/ is the root of the web server, not this page's folder
const APP = '/app' + new URL('.', location.href).pathname;

let runner = null;      // {frame, win, out, runs}: the frame with CheerpJ, once it has started
let running = null;     // the current run: {prefix, lines, ended}
let runCount = 0;
let fileName = 'program.pli';
let loadedText = '';    // the text as last loaded, to know whether it was edited

// ------------------------------------------------------------------ status line

function setStatus(text, {busy = false, error = false} = {}) {
  status.textContent = '';
  status.classList.toggle('error', error);
  if (busy) {
    const s = document.createElement('span');
    s.className = 'spinner';
    status.append(s);
  }
  status.append(text);
}

// ------------------------------------------------------------------ editor

function updateGutter() {
  const n = source.value.split('\n').length;
  let s = '';
  for (let i = 1; i <= n; i++) s += i + '\n';
  gutter.textContent = s;
  gutter.scrollTop = source.scrollTop;
}

function setSource(text, name) {
  source.value = text;
  loadedText = text;
  fileName = name || 'program.pli';
  updateGutter();
  source.scrollTop = 0;
}

source.addEventListener('input', () => {
  updateGutter();
  try { localStorage.setItem(STORE, JSON.stringify({text: source.value, name: fileName})); } catch (e) { /* private mode */ }
});
source.addEventListener('scroll', () => { gutter.scrollTop = source.scrollTop; });
source.addEventListener('keydown', e => {
  if (e.key === 'Tab' && !e.shiftKey && !e.ctrlKey && !e.metaKey) {
    e.preventDefault();
    document.execCommand('insertText', false, '   ');
  } else if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
    e.preventDefault();
    if (!runBtn.disabled) run();
  }
});

// ------------------------------------------------------------------ examples

async function loadExamples() {
  const list = await (await fetch('examples.json')).json();
  $('version').textContent = 'plic ' + list.version;
  const groups = new Map();
  for (const ex of list.examples) {
    if (!groups.has(ex.category)) {
      const g = document.createElement('optgroup');
      g.label = ex.category;
      groups.set(ex.category, g);
      examples.append(g);
    }
    const o = document.createElement('option');
    o.value = ex.file;
    o.textContent = ex.title;
    groups.get(ex.category).append(o);
  }
  return list;
}

async function openExample(file) {
  const text = await (await fetch('examples/' + file)).text();
  setSource(text, file);
  try { localStorage.setItem(STORE, JSON.stringify({text, name: file})); } catch (e) { /* ignore */ }
}

examples.addEventListener('change', async () => {
  const file = examples.value;
  examples.value = '';
  if (!file) return;
  if (source.value !== loadedText && source.value.trim() !== '' &&
      !confirm('Replace your edited program with this example?')) return;
  await openExample(file);
});

// ------------------------------------------------------------------ sharing

function toBase64Url(bytes) {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
function fromBase64Url(s) {
  const bin = atob(s.replace(/-/g, '+').replace(/_/g, '/'));
  return Uint8Array.from(bin, c => c.charCodeAt(0));
}
async function pipe(bytes, stream) {
  return new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(stream)).arrayBuffer());
}

async function shareLink() {
  const bytes = new TextEncoder().encode(source.value);
  let hash;
  if ('CompressionStream' in window) hash = 'z=' + toBase64Url(await pipe(bytes, new CompressionStream('deflate-raw')));
  else hash = 'code=' + toBase64Url(bytes);
  return location.origin + location.pathname + '#' + hash;
}

async function sourceFromHash() {
  const h = new URLSearchParams(location.hash.slice(1));
  if (h.has('z')) return new TextDecoder().decode(await pipe(fromBase64Url(h.get('z')), new DecompressionStream('deflate-raw')));
  if (h.has('code')) return new TextDecoder().decode(fromBase64Url(h.get('code')));
  return null;
}

shareBtn.addEventListener('click', async () => {
  const url = await shareLink();
  history.replaceState(null, '', url);
  try {
    await navigator.clipboard.writeText(url);
    if (!running) setStatus('Link copied. The link holds the whole program.');
  } catch (e) {
    if (!running) setStatus('The link to this program is in the address bar.');
  }
});

// ------------------------------------------------------------------ the Java frame

function startRunner() {
  return new Promise((resolve, reject) => {
    const frame = document.createElement('iframe');
    frame.title = 'Program output';
    frame.className = 'starting';
    frame.src = 'runner.html';
    frame.addEventListener('load', async () => {
      try {
        const win = frame.contentWindow;
        await win.cheerpjInit({version: 17, status: 'none', wasmGC: params.get('wasmgc') === '1'});
        const r = {frame, win, out: win.document.getElementById('out'), runs: 0, seen: 0};
        // copy what CheerpJ writes into the visible output, keeping the newest in view
        const written = win.document.getElementById('console');
        new win.MutationObserver(() => {
          const all = written.textContent;
          if (all.length > r.seen) {
            r.out.append(all.slice(r.seen));
            r.seen = all.length;
          }
          r.out.scrollTop = r.out.scrollHeight;
        }).observe(written, {childList: true, characterData: true, subtree: true});
        resolve(r);
      } catch (e) {
        frame.remove();
        reject(e);
      }
    }, {once: true});
    host.append(frame);
  });
}

function showRunner(r, previous) {
  r.frame.classList.remove('starting');
  if (previous) previous.frame.remove();
}

// a file in the frame's /str/ file system; the bytes must be made in the frame's own
// realm, or CheerpJ does not see them as a Uint8Array
function addFile(r, path, text) {
  r.win.cheerpOSAddStringFile(path, new r.win.TextEncoder().encode(text));
}

function clearOutput(r) {
  r.win.document.getElementById('console').textContent = '';
  r.seen = 0;
  r.out.textContent = '';
}

// ------------------------------------------------------------------ running

function note(text, bad = false) {
  const out = runner.out;
  const s = out.ownerDocument.createElement('span');
  s.className = bad ? 'note bad' : 'note';
  s.textContent = (out.textContent && !out.textContent.endsWith('\n') ? '\n' : '') + text + '\n';
  out.append(s);
  out.scrollTop = out.scrollHeight;
}

function setRunning(on) {
  runBtn.disabled = on || !runner;
  stopBtn.disabled = !on;
  input.disabled = sendBtn.disabled = eofBtn.disabled = !on;
  if (on) input.focus();
}

// the compiler also exits with 1 when it finds errors, so look for its messages
function describeExit(code, seconds, outputText) {
  const t = ` (${seconds.toFixed(1)} s)`;
  if (code === 1 && /^\S+\.pli:\d+: error: /m.test(outputText)) return ['Compilation failed' + t, true];
  switch (code) {
    case 0: return ['Finished' + t, false];
    case 130: return ['Stopped' + t, true];
    default: return [`Ended with return code ${code}` + t, true];
  }
}

async function run() {
  if (!runner || running) return;
  running = {prefix: '', lines: 0, ended: false};
  setRunning(true);
  if (runner.runs >= RECYCLE_AFTER) {
    // a fresh Java frees the memory CheerpJ kept; the next run is slower
    setStatus('Restarting Java to free memory…', {busy: true});
    try {
      const fresh = await startRunner();
      showRunner(fresh, runner);
      runner = fresh;
    } catch (e) {
      /* keep the old one */
    }
  }
  const r = runner, n = ++runCount;
  r.runs++;
  const prefix = `/str/run${n}-`;
  const name = /^[A-Za-z0-9_-]+\.pli$/.test(fileName) ? fileName : 'program.pli';
  running.prefix = prefix;
  clearOutput(r);
  setStatus('Compiling and running…', {busy: true});
  addFile(r, '/str/' + name, source.value);
  const start = performance.now();
  let code;
  try {
    code = await r.win.cheerpjRunMain('pli.playground.Launcher', APP + 'playground.jar',
                                      APP + 'plic.jar', prefix, '-r', '/str/' + name);
  } catch (e) {
    note('The Java runtime failed: ' + e, true);
    code = -1;
  }
  const [text, bad] = describeExit(code, (performance.now() - start) / 1000, r.out.textContent);
  running = null;
  setRunning(false);
  setStatus(text, {error: bad && code !== 130});
  note('— ' + text.toLowerCase(), bad);
  source.focus();
}

function sendLine(line) {
  if (!running || running.ended || !running.prefix) return;
  running.lines++;
  addFile(runner, running.prefix + running.lines, line + '\n');
  const s = runner.out.ownerDocument.createElement('span');
  s.className = 'echo';
  s.textContent = line + '\n';
  runner.out.append(s);
  runner.out.scrollTop = runner.out.scrollHeight;
}

function endInput() {
  if (!running || running.ended || !running.prefix) return;
  running.ended = true;
  addFile(runner, running.prefix + 'end', '');
  input.disabled = sendBtn.disabled = eofBtn.disabled = true;
  note('[end of input]');
}

$('input-form').addEventListener('submit', e => {
  e.preventDefault();
  sendLine(input.value);
  input.value = '';
});
input.addEventListener('keydown', e => {
  if (e.key === 'd' && e.ctrlKey) {
    e.preventDefault();
    endInput();
  }
});
eofBtn.addEventListener('click', endInput);
runBtn.addEventListener('click', run);
stopBtn.addEventListener('click', () => {
  if (!running || !running.prefix) return;
  addFile(runner, running.prefix + 'stop', '');
  stopBtn.disabled = true;
  setStatus('Stopping…', {busy: true});
});

// ------------------------------------------------------------------ start

(async () => {
  updateGutter();
  let list;
  try {
    list = await loadExamples();
  } catch (e) {
    setStatus('Could not load the examples: ' + e, {error: true});
  }
  let text = null;
  try { text = await sourceFromHash(); } catch (e) { /* a damaged link */ }
  if (text !== null) {
    setSource(text, 'program.pli');
  } else {
    let saved = null;
    try { saved = JSON.parse(localStorage.getItem(STORE)); } catch (e) { /* none */ }
    if (saved && typeof saved.text === 'string' && saved.text.trim() !== '') setSource(saved.text, saved.name);
    else if (list) await openExample(list.examples[0].file);
  }

  setStatus('Starting Java…', {busy: true});
  try {
    runner = await startRunner();
  } catch (e) {
    setStatus('Java could not start in this browser: ' + e, {error: true});
    return;
  }
  showRunner(runner, null);
  setRunning(false);
  setStatus('Ready. The first run can take half a minute while Java loads.');
})();
