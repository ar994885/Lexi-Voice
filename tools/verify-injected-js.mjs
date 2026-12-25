#!/usr/bin/env node
// Checks the two things the reader's word paint depends on and no JVM test can reach:
// the injected JavaScript parses and behaves, and the theme injection still carries the
// `::highlight(lexi-tts-word)` rule.
//
// Run from the repository root:  node tools/verify-injected-js.mjs
//
// Scope: this is a syntax and pure-function check. It does not render a page, does not
// run a WebView, and cannot prove anything about what the CSS Custom Highlight API paints
// on a device. Same-sentence fragments are covered here because the offset partition is a
// pure function; the paint itself is a phone check.
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';

const root = process.cwd();
let failures = 0;

function pass(name) {
  console.log(`ok   ${name}`);
}
function fail(name, detail) {
  failures++;
  console.log(`FAIL ${name}${detail ? ` :: ${detail}` : ''}`);
}

function read(rel) {
  return fs.readFileSync(path.join(root, rel), 'utf8');
}

// ---------------------------------------------------------------- extraction

/** The reader's injected script: the single raw string in EpubParser.kt. */
function extractInjectedReaderJs() {
  const src = read('app/src/main/java/com/example/epub/EpubParser.kt');
  const open = src.indexOf('DataNode(\n                    """');
  if (open < 0) throw new Error('injected reader script not found in EpubParser.kt');
  const bodyStart = src.indexOf('"""', open) + 3;
  const bodyEnd = src.indexOf('""".trimIndent()', bodyStart);
  if (bodyEnd < 0) throw new Error('injected reader script is not terminated');
  return src.slice(bodyStart, bodyEnd);
}

/** The `commonCss` template from buildThemeInjectionScript, with its Kotlin holes filled. */
function extractCommonCss() {
  const src = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  const marker = 'val commonCss = """';
  const open = src.indexOf(marker);
  if (open < 0) throw new Error('commonCss not found in EpubWebView.kt');
  const bodyStart = open + marker.length;
  const bodyEnd = src.indexOf('""".trimIndent()', bodyStart);
  if (bodyEnd < 0) throw new Error('commonCss is not terminated');
  let css = src.slice(bodyStart, bodyEnd);
  // Fill the Kotlin holes with representative values. `${...}` first, then `$name`.
  css = css.replace(/\$\{[^}]*\}/g, '#123456');
  css = css.replace(/\$[A-Za-z_][A-Za-z0-9_]*/g, '#123456');
  return css;
}

// ------------------------------------------------------------------ checks

function checkParses(name, code) {
  try {
    new vm.Script(code, { filename: name });
    pass(`${name} parses`);
    return true;
  } catch (e) {
    fail(`${name} parses`, e.message);
    return false;
  }
}

/** A permissive DOM stub: anything the injected script touches exists and does nothing. */
function makeContext() {
  const noop = () => {};
  const element = () => ({
    style: {},
    classList: { add: noop, remove: noop, contains: () => false, toggle: noop },
    setAttribute: noop,
    getAttribute: () => null,
    hasAttribute: () => false,
    removeAttribute: noop,
    appendChild: noop,
    insertBefore: noop,
    remove: noop,
    addEventListener: noop,
    removeEventListener: noop,
    querySelector: () => null,
    querySelectorAll: () => [],
    closest: () => null,
    getBoundingClientRect: () => ({ left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 }),
    scrollIntoView: noop,
    focus: noop,
    blur: noop,
    textContent: '',
    innerHTML: '',
    children: [],
    childNodes: [],
    parentNode: null,
    nodeType: 1
  });

  const document = {
    head: element(),
    body: element(),
    documentElement: element(),
    createElement: () => element(),
    createTextNode: (t) => ({ nodeType: 3, textContent: String(t) }),
    createDocumentFragment: () => element(),
    getElementById: () => null,
    getElementsByName: () => [],
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: noop,
    removeEventListener: noop,
    createRange: () => ({
      setStart: noop,
      setEnd: noop,
      selectNodeContents: noop,
      collapse: noop,
      getBoundingClientRect: () => ({ left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 })
    }),
    createTreeWalker: () => ({ nextNode: () => null, currentNode: null }),
    execCommand: () => true,
    getSelection: () => ({
      toString: () => '',
      removeAllRanges: noop,
      addRange: noop,
      isCollapsed: true,
      rangeCount: 0,
      getRangeAt: () => null
    }),
    elementFromPoint: () => null,
    caretRangeFromPoint: () => null
  };

  const sandbox = {
    console,
    setTimeout: () => 0,
    clearTimeout: noop,
    setInterval: () => 0,
    clearInterval: noop,
    requestAnimationFrame: () => 0,
    cancelAnimationFrame: noop,
    matchMedia: () => ({ matches: false, addEventListener: noop, removeEventListener: noop }),
    getComputedStyle: () => ({ getPropertyValue: () => '' }),
    navigator: { userAgent: 'node', maxTouchPoints: 0 },
    location: { href: 'about:blank' },
    NodeFilter: { SHOW_TEXT: 4, SHOW_ELEMENT: 1, FILTER_ACCEPT: 1, FILTER_REJECT: 2, FILTER_SKIP: 3 },
    Node: { TEXT_NODE: 3, ELEMENT_NODE: 1 },
    document,
    innerWidth: 400,
    innerHeight: 800,
    scrollX: 0,
    scrollY: 0,
    scrollTo: noop,
    devicePixelRatio: 1,
    addEventListener: noop,
    removeEventListener: noop
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  sandbox.self = sandbox;
  sandbox.top = sandbox;
  sandbox.parent = sandbox;
  sandbox.LexiBridge = new Proxy({}, { get: () => noop });
  return sandbox;
}

// Execute the real engine's animation lifecycle with a deterministic DOM
// and clock. Cloned chapter images can emit load events in Android WebView,
// and a re-measure must not abort a committed page turn.
function checkPagedTurnLifecycle(engine) {
  function fixture() {
    const sandbox = makeContext();
    const doc = sandbox.document;
    const handlers = new Map();
    const frames = new Map();
    let clock = 0;
    let frameId = 0;
    const timers = [];
    function enhance(el) {
      const props = {};
      el.style = {
        setProperty(n,v) { props[n]=v; },
        getPropertyValue(n) { return props[n] || ''; },
        removeProperty(n) { delete props[n]; }
      };
      el.appendChild = child => { child.parentNode = el; };
      el.insertBefore = child => { child.parentNode = el; };
      el.removeChild = child => { child.parentNode = null; };
      el.contains = child => child.live === true;
      return el;
    }
    const create = doc.createElement;
    doc.createElement = () => enhance(create());
    enhance(doc.body);
    enhance(doc.documentElement);
    enhance(doc.head);
    doc.body.scrollWidth = 1600;
    doc.documentElement.clientWidth = 400;
    doc.documentElement.scrollWidth = 400;
    doc.documentElement.clientHeight = 800;
    doc.readyState = 'complete';
    doc.addEventListener = (name,fn) => {
      if (!handlers.has(name)) handlers.set(name,[]);
      handlers.get(name).push(fn);
    };
    sandbox.performance = { now: () => clock };
    sandbox.PointerEvent = function() {};
    sandbox.requestAnimationFrame = fn => { const id=++frameId; frames.set(id,fn); return id; };
    sandbox.cancelAnimationFrame = id => frames.delete(id);
    sandbox.setTimeout = fn => { timers.push(fn); return timers.length; };
    sandbox.clearTimeout = () => {};
    sandbox.getComputedStyle = () => ({columnWidth:'360px',columnGap:'40px',backgroundColor:'rgb(0,0,0)'});
    const positions = [];
    let manualEvents = 0;
    const liveSentences = [];
    function selectSentences(selector) {
      const id = selector.match(/data-idx="(\d+)"/);
      if (id) return liveSentences.filter(node => node.getAttribute('data-idx') === id[1]);
      if (selector === '.lexi-s[data-idx]') return liveSentences;
      return [];
    }
    doc.body.querySelectorAll = selectSentences;
    doc.querySelectorAll = selectSentences;
    doc.head.querySelector = selector => selector === 'meta[name="lexi-chapter-load"]'
      ? {getAttribute: () => '123'} : null;
    sandbox.LexiBridge = {
      onPagedPositionChanged(page,total,ratio,visible,token) { positions.push({page,total,ratio,visible,token}); },
      onPageStateChanged(page,total) { positions.push({page,total,ratio:total <= 1 ? 0 : page/(total-1),token:null}); },
      onPageBoundaryReached() {},
      onUserPageNavigation() { manualEvents++; }
    };
    vm.runInContext(engine,vm.createContext(sandbox));
    // Let the engine's initial deferred measure finish.
    while (timers.length) timers.shift()();
    return {api:sandbox.LexiPaged, doc, positions, get manualEvents() { return manualEvents; },
      addSentence(idx, columns) {
        const rects = () => columns.map(col => {
          const x = col*400 - sandbox.LexiPaged.getState().page*400 + 20;
          return {left:x,right:x+100,top:20,bottom:45,width:100,height:25};
        });
        liveSentences.push({
          getAttribute: () => String(idx),
          getClientRects: rects, getBoundingClientRect: () => rects()[0],
          classList: {add(){},remove(){}}
        });
      },
      highlight(idx, follow, force = false) { sandbox.lexiHighlightSentence(idx,follow,force); },
      advance(ms) { clock += ms; }, pointer(name,x,y,elapsed) {
      clock += elapsed;
      const ev={clientX:x,clientY:y,pointerId:1,pointerType:'touch',preventDefault(){}};
      for (const fn of handlers.get(name) || []) fn(ev);
    }, fireImage(live) {
      const t = {tagName:'IMG',live};
      for (const fn of handlers.get('load') || []) fn({target:t});
    }, finish() {
      for (let i=0;i<30 && (frames.size || timers.length);i++) {
        clock+=40;
        const batch=[...frames.values()];frames.clear();
        for (const fn of batch) fn(clock);
        const delayed=timers.splice(0);for (const fn of delayed) fn();
      }
    }};
  }

  for (const style of ['CURL_SHADOW','SLIDE','COVER','SHIFT','FADE','NONE']) {
    const f = fixture();
    f.api.configure({pageAnimation:style,speedMs:300});
    f.api.flip(1);
    // Clone loading is not a live-document geometry change. The chapter in
    // the reported EPUB also has CSS marquees; the three decorative images
    // in chapter 111 provide an independent, concrete trigger for this bug.
    f.fireImage(false);
    f.finish();
    if (f.api.getState().page === 1) pass(style + ': clone image load cannot cancel turn');
    else fail(style + ': clone image load cannot cancel turn', 'page=' + f.api.getState().page);
  }

  const f = fixture();
  f.api.flip(1);
  f.doc.body.scrollWidth = 2000;
  f.fireImage(true);
  f.finish();
  if (f.api.getState().page === 1 && f.api.getState().total === 5)
    pass('live image layout refresh runs after turn commit');
  else fail('live image layout refresh runs after turn commit', JSON.stringify(f.api.getState()));

  const r = fixture();
  r.api.flip(1);
  r.api.recalc();
  r.finish();
  if (r.api.getState().page === 1) pass('unsolicited recalc cannot cancel turn');
  else fail('unsolicited recalc cannot cancel turn', 'page=' + r.api.getState().page);

  const idle = fixture();
  let recalcCalls = 0;
  const originalRecalc = idle.api.recalc;
  idle.api.recalc = function(...args) { recalcCalls++; return originalRecalc.apply(this,args); };
  idle.fireImage(false);
  if (recalcCalls === 0) pass('clone and hidden probe image loads do not remeasure');
  else fail('clone and hidden probe image loads do not remeasure', String(recalcCalls));
  idle.fireImage(true);
  if (recalcCalls === 1) pass('live chapter image loads still remeasure');
  else fail('live chapter image loads still remeasure', String(recalcCalls));

  const cancel = fixture();
  cancel.pointer('pointerdown',300,400,0);
  cancel.pointer('pointermove',280,400,200);
  cancel.doc.body.scrollWidth=2000;
  cancel.fireImage(true);
  cancel.pointer('pointerup',280,400,10);
  cancel.finish();
  if (cancel.api.getState().page === 0 && cancel.api.getState().total === 5)
    pass('short drag springs back and still applies deferred live measurement');
  else fail('short drag springs back and still applies deferred live measurement', JSON.stringify(cancel.api.getState()));

  const back = fixture();
  back.api.goToPage(2,false);
  back.api.flip(-1);
  back.fireImage(false);
  back.finish();
  if (back.api.getState().page === 1) pass('backward turn also survives clone image load');
  else fail('backward turn also survives clone image load', String(back.api.getState().page));

  // Reproduce the observed 9 -> 8 -> 7 -> 6 -> 5 reopen drift. The old
  // 220 ms lock expires while the initial layout still reports 8 pages.
  const drift = fixture();
  drift.doc.body.scrollWidth = 3200;
  drift.api.recalc();
  drift.api.goToRatio(1, false);
  drift.finish();
  drift.advance(1000);
  drift.doc.body.scrollWidth = 3600;
  drift.fireImage(true);
  if (drift.api.getState().page === 8 && drift.api.getState().total === 9)
    pass('late 8-to-9 page layout retains saved last-page destination');
  else fail('late 8-to-9 page layout retains saved last-page destination', JSON.stringify(drift.api.getState()));

  // Use the native bridge's persisted value for each subsequent reopen.
  // A provisional 8-page count is enough to reproduce the recording's
  // exact one-page-per-reopen pattern when the old timer expires.
  const reopen = (ratio, initialTotal = 8, finalTotal = 9) => {
    const x = fixture();
    x.doc.body.scrollWidth = initialTotal * 400;
    x.api.recalc(0);
    x.api.goToRatio(ratio, false);
    const early = x.positions.at(-1);
    x.finish();
    x.advance(1500);
    x.doc.body.scrollWidth = finalTotal * 400;
    x.fireImage(true);
    return {x,early,final:x.positions.at(-1)};
  };
  let allStable = true;
  let bridgeStable = true;
  for (let p=0; p<9; p++) {
    let ratio = p/8;
    for (let round=0; round<5; round++) {
      const result = reopen(ratio);
      allStable &&= result.final.page === p && result.final.total === 9;
      bridgeStable &&= result.early.ratio === ratio && result.final.ratio === ratio && result.final.token === '123';
      ratio = result.final.ratio;
    }
  }
  if (allStable) pass('every page 1 through 9 survives five reopen cycles with late reflow');
  else fail('every page 1 through 9 survives five reopen cycles with late reflow');
  if (bridgeStable) pass('bridge keeps unquantized resume ratio and document token even before reflow');
  else fail('bridge keeps unquantized resume ratio and document token even before reflow');

  const one = reopen(0.625, 1);
  if (one.early.ratio === 0.625 && one.final.page === 5)
    pass('provisional single page cannot erase a nonzero resume position');
  else fail('provisional single page cannot erase a nonzero resume position');

  const manual = reopen(0.75).x;
  manual.api.goToPage(2,false);
  manual.doc.body.scrollWidth=4000;
  manual.fireImage(true);
  if (manual.api.getState().page === 2 && manual.api.getSavedRatio() === 2/9)
    pass('explicit page jump replaces restore intent before another late remeasure');
  else fail('explicit page jump replaces restore intent before another late remeasure');

  const turnAfterRestore = reopen(0.75).x;
  turnAfterRestore.api.flip(-1);
  turnAfterRestore.finish();
  turnAfterRestore.doc.body.scrollWidth=4000;
  turnAfterRestore.fireImage(true);
  if (turnAfterRestore.api.getState().page === 5 && turnAfterRestore.api.getSavedRatio() === 5/9)
    pass('committed page turn replaces restore intent');
  else fail('committed page turn replaces restore intent');

  const cancelled = reopen(0.75).x;
  cancelled.pointer('pointerdown',300,400,0);
  cancelled.pointer('pointermove',280,400,200);
  cancelled.pointer('pointerup',280,400,10);
  cancelled.finish();
  cancelled.doc.body.scrollWidth=4000;
  cancelled.fireImage(true);
  if (cancelled.api.getState().page === 7 && cancelled.api.getSavedRatio() === 0.75)
    pass('cancelled drag retains restore intent through late remeasure');
  else fail('cancelled drag retains restore intent through late remeasure');

  const boundary = reopen(0.75).x;
  boundary.api.recalc(0);
  boundary.doc.body.scrollWidth=4000;
  boundary.fireImage(true);
  const startsAtFirst = boundary.api.getState().page === 0;
  boundary.api.recalc(-1);
  boundary.doc.body.scrollWidth=4400;
  boundary.fireImage(true);
  if (startsAtFirst && boundary.api.getState().page === 10 && boundary.api.getSavedRatio() === 1)
    pass('explicit chapter start and backward chapter-end navigation retain priority');
  else fail('explicit chapter start and backward chapter-end navigation retain priority');

  const speak = fixture();
  speak.addSentence(0,[0]);
  speak.addSentence(5,[0,1]);
  speak.addSentence(6,[1]);
  speak.addSentence(12,[2]);
  speak.api.goToPage(2,false);
  if (speak.api.getVisibleSentenceIndex() === 12 && speak.positions.at(-1).visible === 12)
    pass('fresh TTS start uses first visible live sentence instead of chapter zero');
  else fail('fresh TTS start uses first visible live sentence instead of chapter zero');
  speak.api.goToPage(1,false);
  if (speak.api.getVisibleSentenceIndex() === 5)
    pass('split sentence is visible on its continuation page');
  else fail('split sentence is visible on its continuation page');
  speak.api.setSpeechFollow(true);
  speak.highlight(5,true);
  if (speak.api.getState().page === 1)
    pass('reading a split sentence does not pull back to its first column');
  else fail('reading a split sentence does not pull back to its first column');
  speak.api.goToUserPage(2);
  speak.highlight(0,true);
  if (speak.api.getState().page === 2 && speak.manualEvents === 1)
    pass('manual slider navigation suppresses auto-follow before Kotlin callback');
  else fail('manual slider navigation suppresses auto-follow before Kotlin callback');
  speak.api.setSpeechFollow(true);
  speak.highlight(0,true);
  if (speak.api.getState().page === 0)
    pass('explicit Follow returns to the spoken sentence');
  else fail('explicit Follow returns to the spoken sentence');
  speak.api.configure({pageAnimation:'NONE'});
  speak.api.flip(1);
  speak.highlight(0,true);
  if (speak.api.getState().page === 1 && speak.manualEvents === 2)
    pass('instant page turn yields to manual browsing');
  else fail('instant page turn yields to manual browsing');
  speak.api.goToPage(3,false);
  if (speak.api.getVisibleSentenceIndex() === 12)
    pass('ornamental last page uses nearest preceding real sentence');
  else fail('ornamental last page uses nearest preceding real sentence');
  speak.api.setSpeechFollow(false);
  speak.highlight(0,true,true);
  if (speak.api.getState().page === 0)
    pass('explicit bookmark jump retains priority even when Follow is disabled');
  else fail('explicit bookmark jump retains priority even when Follow is disabled');

  const browsing = fixture();
  browsing.addSentence(0,[0]);
  browsing.addSentence(5,[1]);
  browsing.api.setSpeechFollow(true);
  browsing.pointer('pointerdown',300,400,0);
  browsing.pointer('pointermove',100,400,100);
  browsing.highlight(0,true);
  browsing.pointer('pointerup',100,400,10);
  browsing.finish();
  browsing.highlight(0,true);
  if (browsing.api.getState().page === 1 && browsing.manualEvents === 1)
    pass('speech update during paper curl cannot cancel or undo a manual turn');
  else fail('speech update during paper curl cannot cancel or undo a manual turn', JSON.stringify(browsing.api.getState()));

  const jump = fixture();
  jump.api.flip(1);
  jump.api.recalc(2);
  jump.finish();
  if (jump.api.getState().page === 2) pass('explicit page restore wins over active animation');
  else fail('explicit page restore wins over active animation', String(jump.api.getState().page));
}

function loadReader(js) {
  const sandbox = makeContext();
  const context = vm.createContext(sandbox);
  new vm.Script(js, { filename: 'injected-reader.js' }).runInContext(context);
  return sandbox;
}

/** A text node stand-in with the only property the range builder reads. */
function textNode(text) {
  return { nodeType: 3, textContent: text };
}

function makeDocumentForRanges(nodes) {
  const ranges = [];
  return {
    ranges,
    document: {
      createRange: () => {
        const range = {
          start: null,
          end: null,
          setStart(node, offset) {
            this.start = { node, offset };
          },
          setEnd(node, offset) {
            this.end = { node, offset };
          }
        };
        ranges.push(range);
        return range;
      }
    }
  };
}

function checkPartition(win) {
  if (typeof win.lexiPartitionRange !== 'function') {
    fail('lexiPartitionRange exists');
    return;
  }
  const cases = [
    { name: 'single fragment', lengths: [20], start: 5, end: 9, want: [{ index: 0, from: 5, to: 9 }] },
    {
      name: 'word inside the second fragment',
      lengths: [10, 12],
      start: 12,
      end: 16,
      want: [{ index: 1, from: 2, to: 6 }]
    },
    {
      name: 'range crossing two fragments',
      lengths: [10, 12],
      start: 8,
      end: 14,
      want: [{ index: 0, from: 8, to: 10 }, { index: 1, from: 0, to: 4 }]
    },
    {
      name: 'range covering the whole sentence',
      lengths: [4, 4, 4],
      start: 0,
      end: 12,
      want: [{ index: 0, from: 0, to: 4 }, { index: 1, from: 0, to: 4 }, { index: 2, from: 0, to: 4 }]
    },
    { name: 'range past the end yields nothing', lengths: [4], start: 9, end: 12, want: [] }
  ];
  for (const c of cases) {
    const got = win.lexiPartitionRange(c.lengths, c.start, c.end);
    if (JSON.stringify(got) === JSON.stringify(c.want)) {
      pass(`partition: ${c.name}`);
    } else {
      fail(`partition: ${c.name}`, `got ${JSON.stringify(got)} want ${JSON.stringify(c.want)}`);
    }
  }
}

function checkRangeAcrossNodes(win) {
  if (typeof win.lexiRangeAcrossNodes !== 'function') {
    fail('lexiRangeAcrossNodes exists');
    return;
  }
  const nodes = [textNode('Hello '), textNode('big'), textNode(' world')];
  const probe = { created: [] };
  const sandbox = makeContext();
  sandbox.document = {
    ...sandbox.document,
    createRange: () => ({
      setStart(node, offset) {
        probe.created.push(['start', node.textContent, offset]);
      },
      setEnd(node, offset) {
        probe.created.push(['end', node.textContent, offset]);
      }
    })
  };
  const context = vm.createContext(sandbox);
  const rebuilt = new vm.Script(`(${win.lexiRangeAcrossNodes.toString()})`, {
    filename: 'range-across.js'
  }).runInContext(context);
  // 'Hello ' is 0..6, 'big' is 6..9, ' world' is 9..15: offsets 8 and 14 land inside the
  // second and third nodes respectively.
  rebuilt(nodes, 8, 14);
  const want = [['start', 'big', 2], ['end', ' world', 5]];
  if (JSON.stringify(probe.created) === JSON.stringify(want)) {
    pass('range across two text nodes maps both offsets');
  } else {
    fail('range across two text nodes maps both offsets', JSON.stringify(probe.created));
  }
}

function checkThemeCss() {
  const css = extractCommonCss();
  const rule = css.match(/::highlight\(lexi-tts-word\)\s*\{([^}]*)\}/);
  if (!rule) {
    fail('theme CSS defines ::highlight(lexi-tts-word)');
    return;
  }
  pass('theme CSS defines ::highlight(lexi-tts-word)');
  const body = rule[1];
  if (/background-color\s*:/.test(body)) {
    pass('word paint has a background tint');
  } else {
    fail('word paint has a background tint');
  }
  // The word must never invert or replace the sentence's text colour.
  if (/(^|[;{\s])color\s*:/.test(body)) {
    fail('word paint does not override the text colour', body.trim());
  } else {
    pass('word paint does not override the text colour');
  }
  if (/text-shadow\s*:/.test(body)) {
    pass('word paint carries the glow');
  } else {
    fail('word paint carries the glow');
  }
  if (/\.lexi-s\.lexi-active\s*\{[^}]*background-color/.test(css)) {
    pass('sentence highlight is still defined');
  } else {
    fail('sentence highlight is still defined');
  }
}

// Theme injection must not move or fade the document. The paged engine owns
// its transforms; Continuous Flow may explicitly animate a newly loaded chapter.
function checkChapterEntryAnimation() {
  const src = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  const start = src.indexOf('return """', src.indexOf('internal fun buildThemeInjectionScript(')) + 'return """'.length;
  const end = src.indexOf('""".trimIndent()', start);
  const theme = src.slice(start, end)
    .replace('$fullCss', 'body { color: black; }')
    .replace('${if (settings.pageTurnSound) "true" else "false"}', 'false')
    .replace('${if (isPaged) "true" else "false"}', 'false');
  const entry = src.match(/internal fun buildChapterEntryAnimationScript\(\): String =\s*"""([\s\S]*?)"""\.trimIndent\(\)/)?.[1];
  for (const paged of [false, true]) {
    const sandbox = makeContext();
    let animations = 0;
    sandbox.document.body.animate = () => { animations++; };
    const ctx = vm.createContext(sandbox);
    sandbox.window.__lexiPagedMode = paged;
    sandbox.window.__lexiFlipWrapped = paged;
    const apply = new vm.Script(theme);
    apply.runInContext(ctx);
    apply.runInContext(ctx);
    const mode = paged ? 'paged' : 'scroll';
    if (animations === 0) pass(mode + ': repeated theme application never animates the chapter');
    else fail(mode + ': repeated theme application never animates the chapter', String(animations));
    if (!entry) {
      fail('explicit chapter entry script exists');
      continue;
    }
    const enter = new vm.Script(entry);
    enter.runInContext(ctx);
    enter.runInContext(ctx);
    if (animations === (paged ? 0 : 1)) pass(mode + ': explicit chapter entry is safe and runs at most once');
    else fail(mode + ': explicit chapter entry is safe and runs at most once', String(animations));
  }
}

// The active document is identified by a navigation token, never by the
// shared base URL. These are pure bridge/source checks, not WebView screenshots.
function checkChapterLoadProtocol() {
  const src = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  const probe = src.match(/internal fun buildChapterReadyProbe\(\): String =\s*"""([\s\S]*?)"""\.trimIndent\(\)/)?.[1];
  if (!probe) { fail('chapter-ready probe exists'); return; }
  const sandbox = makeContext();
  const ctx = vm.createContext(sandbox);
  const script = new vm.Script(probe);
  for (const [ready, marker, expected] of [
    ['loading', '4', null], ['complete', null, null], ['complete', '4', '4']
  ]) {
    sandbox.document.readyState = ready;
    sandbox.document.head.querySelector = () => marker == null ? null : { content: marker };
    const actual = script.runInContext(ctx);
    if (actual === expected) pass('document probe: ' + ready + ', marker=' + marker);
    else fail('document probe: ' + ready + ', marker=' + marker, String(actual));
  }
  const surface = read('app/src/main/java/com/example/ui/components/ReaderChapterSurface.kt');
  for (const file of ['EpubWebView.kt', 'PagedReader.kt']) {
    const reader = read('app/src/main/java/com/example/ui/components/' + file);
    const update = reader.slice(reader.indexOf('update = { surface ->'), reader.indexOf('onRelease = { surface ->'));
    const finished = reader.slice(reader.indexOf('override fun onPageFinished('), reader.indexOf('override fun onRenderProcessGone('));
    if (!update.includes('wv.scrollTo(0, 0)') &&
        update.indexOf('surface.beginLoad(') >= 0 &&
        update.indexOf('surface.beginLoad(') < update.indexOf('wv.loadDataWithBaseURL(') &&
        update.includes('stampReaderChapterDocument('))
      pass(file + ': candidate allocated before load, no outgoing reset');
    else fail(file + ': candidate allocated before load, no outgoing reset');
    if (finished.indexOf('surface.acceptDocument') >= 0 &&
        finished.indexOf('surface.acceptDocument') < finished.indexOf('surface.present(') &&
        finished.indexOf('surface.present(') < finished.indexOf('pageLoadedKey = lastLoadedKey') &&
        !finished.includes('buildChapterEntryAnimationScript()'))
      pass(file + ': token checked, positions before presentation, no entry fade');
    else fail(file + ': token checked, positions before presentation, no entry fade');
  }
  if (surface.includes('epoch.accept(request, result)') &&
      surface.includes('postVisualStateCallback(request') &&
      surface.includes('if (finished || !isCurrent(request) || !canPresent()) return'))
    pass('native handoff checks document and visual callback generation');
  else fail('native handoff checks document and visual callback generation');

  const begin = surface.slice(surface.indexOf('fun beginLoad('), surface.indexOf('fun isCurrent('));
  const finish = surface.slice(surface.indexOf('fun finish()'), surface.indexOf('fun position()'));
  const timeout = surface.slice(surface.indexOf('private fun armWatchdog('), surface.indexOf('fun acceptDocument('));
  if (begin.indexOf('releasePending()') < begin.indexOf('createContent()') &&
      begin.includes('addView(incoming, 0, fullSize)') &&
      begin.includes('incoming.settings.offscreenPreRaster = true') &&
      !surface.includes('Bitmap') && !surface.includes('Canvas('))
    pass('incoming attached behind active WebView, superseded candidate released before allocation');
  else fail('incoming attached behind active WebView, superseded candidate released before allocation');
  if (finish.indexOf('buffers.commit()') < finish.indexOf('incoming.bringToFront()') &&
      finish.indexOf('incoming.bringToFront()') < finish.indexOf('destroyContent(outgoing)') &&
      surface.includes('incoming.postVisualStateCallback(request') &&
      !surface.includes('finish(false)'))
    pass('only compositor-ready candidate replaces active renderer');
  else fail('only compositor-ready candidate replaces active renderer');
  if (timeout.includes('releasePending()') && !timeout.includes('buffers.commit()') &&
      timeout.includes('retryAction?.invoke()') && !timeout.includes('blocker.visibility = View.GONE'))
    pass('failed candidate leaves previous page intact and offers retry');
  else fail('failed candidate leaves previous page intact and offers retry');
  if (surface.includes('listOfNotNull(active, pending).forEach') &&
      surface.includes('buffers.releaseActive()?.let(destroyContent)') &&
      surface.includes('buffers.discardPending()?.let(destroyContent)'))
    pass('surface pauses, resumes and releases both renderer buffers');
  else fail('surface pauses, resumes and releases both renderer buffers');
  for (const file of ['EpubWebView.kt','PagedReader.kt']) {
    const reader = read('app/src/main/java/com/example/ui/components/' + file);
    if (reader.includes('lastLoadedKey == latestContentKey') &&
        reader.includes('isDisplayed(this@apply)') &&
        reader.includes('canPresent = { isRequested(wv) && wv.chapterLoadToken == token }') &&
        !reader.includes('removeCallbacksAndMessages(null)') &&
        reader.includes('surfaceRef?.dispose()'))
      pass(file + ': obsolete views cannot write progress, navigate or clear shared handler');
    else fail(file + ': obsolete views cannot write progress, navigate or clear shared handler');
  }

  // Execute the actual Kotlin position script for the forward, back, saved
  // position and anchor cases. The scroll targets must never request smooth
  // animation during initial presentation.
  const template = src.match(/internal fun buildScrollChapterPositionScript[\s\S]*?return """([\s\S]*?)"""\.trimIndent\(\)/)?.[1];
  if (!template) { fail('initial scroll position script exists'); return; }
  const cases = [
    { page: 0, anchor: null, active: -1, restore: 0, want: ['scroll:0'] },
    { page: -1, anchor: null, active: -1, restore: 0, want: ['scroll:0','scroll:4200'] },
    { page: 0, anchor: 'footnote', active: -1, restore: 0, want: ['scroll:0','anchor'] },
    { page: 0, anchor: null, active: 12, restore: 0, want: ['scroll:0','highlight:12:false','sentence'] },
    { page: 0, anchor: null, active: -1, restore: 600, want: ['scroll:0','scroll:200'] },
  ];
  for (const c of cases) {
    const code = template.replace(/\$initialPage/g, c.page)
      .replace(/\$anchorJson/g, JSON.stringify(c.anchor))
      .replace(/\$activeSentence/g, c.active).replace(/\$restoreY/g, c.restore)
      .replace(/\$paged/g, 'false');
    const actual = [];
    const context = {
      window: {
        devicePixelRatio: 3,
        scrollTo: o => actual.push(o.behavior === 'instant' ? 'scroll:' + o.top : 'animated-scroll'),
        lexiHighlightSentence: (i, smooth) => actual.push('highlight:' + i + ':' + smooth),
      },
      document: {
        documentElement: {scrollHeight: 4200},
        getElementById: id => id === 'footnote' ? {
          scrollIntoView: o => actual.push(o.behavior === 'instant' ? 'anchor' : 'animated-anchor')
        } : null,
        querySelector: () => ({
          scrollIntoView: o => actual.push(o.behavior === 'instant' ? 'sentence' : 'animated-sentence')
        }),
      }
    };
    try {
      vm.runInNewContext(code, context);
      if (JSON.stringify(actual) === JSON.stringify(c.want))
        pass('initial position: ' + JSON.stringify(c.want));
      else fail('initial position: ' + JSON.stringify(c.want), JSON.stringify(actual));
    } catch (e) { fail('initial position script', e.message); }
  }

  const screen = read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  const ring = read('app/src/main/java/com/example/ui/components/ReaderPullRing.kt');
  if (screen.includes('translationY = pullPaperOffsetDp.dp.toPx()') &&
      screen.includes('paperOffsetDp = if (readerSettings.readingMode == ReaderMode.SCROLL) pullPaperOffsetDp') &&
      ring.includes('height(gap.dp).clipToBounds()') &&
      src.includes('pullStartRawY - event.rawY') && src.includes('event.rawY - pullStartRawY'))
    pass('pull gap follows translated paper; raw coordinates remain stable');
  else fail('pull gap follows translated paper; raw coordinates remain stable');
}

// A slider command from page 4 of Chapter A must not jump to page 4
// when Chapter B's WebView finishes. Lifecycle resumes must not replay it either.
function checkReaderNavigationCommands() {
  const screen = read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  const paged = read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  const scroll = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  for (const trigger of ['targetPageTrigger', 'pageFlipTrigger', 'scrollFractionTrigger']) {
    if (screen.includes('var ' + trigger + ' by remember(bookId, uiState.currentChapterIndex, readerSettings.readingMode)'))
      pass(trigger + ': scoped to book/chapter/mode');
    else fail(trigger + ': scoped to book/chapter/mode');
  }
  for (const [name, source, effect, stamp] of [
    ['paged slider', paged, 'targetPageTrigger', 'lastHandledPageJumpTs'],
    ['paged volume turn', paged, 'pageFlipTrigger', 'lastHandledFlipTs'],
    ['paged ratio', paged, 'ratioJumpTrigger', 'lastHandledRatioJumpTs'],
    ['scroll volume turn', scroll, 'pageFlipTrigger', 'lastHandledFlipTs']
  ]) {
    const block = source.slice(source.indexOf('LaunchedEffect(' + effect), source.indexOf('LaunchedEffect(', source.indexOf('LaunchedEffect(' + effect) + 16));
    if (block.includes('if (trigger.second == ' + stamp + ') return@LaunchedEffect') &&
        block.indexOf(stamp + ' = trigger.second') < block.indexOf('wv.evaluateJavascript(') &&
        block.includes(stamp + ' = trigger.second'))
      pass(name + ': consumed once only after the correct document is ready');
    else fail(name + ': consumed once only after the correct document is ready');
  }
}

function checkPagedTtsFollow() {
  const reader = read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  const paged = read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  if (reader.includes('if (resumesPausedPlayer)') &&
      reader.includes('TtsPlaybackService.ACTION_TOGGLE_PLAY_PAUSE') &&
      reader.includes('val visible = pagedVisibleSentence.takeIf') &&
      reader.includes('val startIdx = visible ?: savedStart') &&
      reader.includes('onUserPageNavigation = { followEnabled = false }') &&
      paged.includes('window.LexiPaged.setSpeechFollow($followSpeech)') &&
      paged.includes('lexiHighlightSentence($activeSentenceIndex, $navigate, $jumpToHighlightedSentence)') &&
      paged.includes('latestOnVisibleSentenceChanged(state.visibleSentence)'))
    pass('native fresh Play uses valid visible sentence; paused Resume and Follow stay separate');
  else fail('native fresh Play uses valid visible sentence; paused Resume and Follow stay separate');
}

function checkPagedResumeBridge() {
  const paged = read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  if (paged.includes('chapterLoadToken == token') &&
      paged.includes('fun onPagedPositionChanged(currentPage: Int, totalPages: Int, savedRatio: Double, visibleSentence: Int, documentToken: String)') &&
      paged.includes('val token = documentToken.toLongOrNull() ?: return') &&
      (paged.match(/latestOnProgressRatioChanged\(state.savedRatio\)/g) || []).length === 2 &&
      !paged.includes('fun onPageStateChanged(currentPage: Int, totalPages: Int)'))
    pass('native paged bridge preserves intended ratio and rejects obsolete document callbacks');
  else fail('native paged bridge preserves intended ratio and rejects obsolete document callbacks');
}

// The Dec 25 04:56 recording shows the bottom bar changing a nine-page
// chapter to ten pages during exit. The route, not the parent NavHost, owns
// the bar padding; outgoing WebView events must not overwrite the last place.
function checkReaderExitViewport() {
  const main = read('app/src/main/java/com/example/MainActivity.kt');
  const reader = read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  const host = main.slice(main.indexOf(') { innerPadding ->'), main.indexOf('composable(Routes.LIBRARY)'));
  const readerRoute = main.slice(main.indexOf('route = Routes.READER,'), main.indexOf('route = Routes.M4B_PLAYER,'));
  const barRoutes = ['LIBRARY','AUDIOBOOKS','STUDIO','RECENT_EXPORTS','PASTE_SPEAK','FOLDERS','SETTINGS'];
  if (host.includes('Box(modifier = Modifier.fillMaxSize())') &&
      !host.includes('calculateBottomPadding') &&
      !readerRoute.includes('BarPaddedDestination') &&
      barRoutes.every(route => main.includes('composable(Routes.' + route + ') {\n                    BarPaddedDestination(innerPadding) {')) &&
      main.includes('BarPaddedDestination(innerPadding) {\n                InAppFloatingTtsPopup('))
    pass('full-screen reader viewport is independent of shared bar, other destinations retain padding');
  else fail('full-screen reader viewport is independent of shared bar, other destinations retain padding');
  const freeze = reader.slice(reader.indexOf('val freezeViewport by'),reader.indexOf('LaunchedEffect(readerSettings.readingMode)'));
  if (freeze.indexOf('flushViewport()') >= 0 &&
      freeze.indexOf('flushViewport()') < freeze.indexOf('viewportFrozen = true') &&
      freeze.includes('Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> freezeViewport()') &&
      freeze.includes('Lifecycle.Event.ON_RESUME -> viewportFrozen = false') &&
      (reader.match(/freezeViewport\(\)\s+onBack\(\)/g) || []).length === 2)
    pass('back and lifecycle exits save once before freezing, resume unlocks');
  else fail('back and lifecycle exits save once before freezing, resume unlocks');
  if (reader.includes('onProgressRatioChanged = { ratio ->\n                                    if (!viewportFrozen)') &&
      reader.includes('onScrollChanged = { y ->\n                                    if (!viewportFrozen)') &&
      reader.includes('if (!viewportFrozen) chapterProgressRatio = fraction') &&
      (reader.match(/onPageStateChanged = \{ cur, tot ->\s+if \(!viewportFrozen\)/g) || []).length === 2)
    pass('late exit-time page and scroll reports cannot update the saved viewport');
  else fail('late exit-time page and scroll reports cannot update the saved viewport');
}

function checkReaderViewportResume() {
  const screen = read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  const model = read('app/src/main/java/com/example/ui/ReaderViewModel.kt');
  const open = model.slice(model.indexOf('fun openBook('), model.indexOf('private fun preloadNeighborChapters('));
  const navigate = model.slice(model.indexOf('fun selectChapter('), model.indexOf('fun syncChapterFromTts('));
  if (screen.includes('observedUiState.takeIf { it.readerSessionId == readerSessionId }') &&
      open.indexOf('lastScrollWriteJob?.join()') < open.indexOf('libraryRepo.getBookById(bookId)') &&
      open.indexOf('pagedRatioJob?.join()') < open.indexOf('libraryRepo.getBookById(bookId)'))
    pass('reader reopen waits for previous saves and rejects stale session');
  else fail('reader reopen waits for previous saves and rejects stale session');
  if (screen.includes('mutableFloatStateOf(uiState.initialPagedRatio)') &&
      open.includes('initialPagedRatio = seed.pagedRatio') &&
      navigate.includes('initialPagedRatio = 0f') &&
      navigate.includes('initialPageOnLoad = if (jumpToEnd) -1 else 0'))
    pass('saved ratio only seeds reopen, not ordinary chapter navigation');
  else fail('saved ratio only seeds reopen, not ordinary chapter navigation');
  if (screen.includes('if (!viewportFrozen && viewportPresented && !uiState.isLoading && uiState.book?.id == bookId)') &&
      !screen.includes('LaunchedEffect(uiState.currentChapterIndex) {\n        if (readerSettings.readingMode == ReaderMode.PAGED)'))
    pass('no placeholder page saved before actual presentation');
  else fail('no placeholder page saved before actual presentation');
}

// -------------------------------------------------------------------- main

try {
  const injected = extractInjectedReaderJs();
  checkParses('injected reader JS', injected);
  const win = loadReader(injected);
  if (typeof win.lexiRepaintWordHighlight === 'function') {
    pass('lexiRepaintWordHighlight is installed');
  } else {
    fail('lexiRepaintWordHighlight is installed');
  }
  checkPartition(win);
  checkRangeAcrossNodes(win);
  checkThemeCss();
  checkChapterEntryAnimation();
  checkChapterLoadProtocol();
  checkReaderNavigationCommands();
  checkReaderViewportResume();
  checkReaderExitViewport();
  checkPagedResumeBridge();
  checkPagedTtsFollow();

  checkParses('paged-engine.js', read('app/src/main/assets/paged-engine.js'));
  const engine = read('app/src/main/assets/paged-engine.js');
  checkPagedTurnLifecycle(engine);
  if (/global\.lexiPartitionRange/.test(engine)) {
    pass('paged engine uses the shared fragment partition');
  } else {
    fail('paged engine uses the shared fragment partition');
  }
} catch (e) {
  fail('verification script', e.stack || e.message);
}

console.log(failures === 0 ? 'injected JS: all checks passed' : `injected JS: ${failures} failed`);
process.exit(failures === 0 ? 0 : 1);
