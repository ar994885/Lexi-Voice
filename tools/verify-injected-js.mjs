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

  checkParses('paged-engine.js', read('app/src/main/assets/paged-engine.js'));
  const engine = read('app/src/main/assets/paged-engine.js');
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
