#!/usr/bin/env node
// Regression for Flow TOC gutter repair on dense numeric navigation indexes,
// exercised against the ACTUAL unchanged OEBPS/Text/c03.xhtml, common.css, and
// numbers.css from dev-epubs/LexiVoice-Reader-Compatibility-Stress.epub.

import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import vm from 'node:vm';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const stressPath = path.join(root, 'dev-epubs', 'LexiVoice-Reader-Compatibility-Stress.epub');
const compatCode = fs.readFileSync(path.join(root, 'app/src/main/assets/reader-compatibility.js'), 'utf8');

const EXPECTED_STRESS_SHA256 = 'e9b41516189bd01d59badc5104ad6440b985c2dccaa5dfb2cac8b795186e1ba2';
const VIEWPORT_WIDTH = 390;

let passed = 0;
function pass(msg) {
  passed++;
  console.log('PASS:', msg);
}

function unzipText(archive, entry) {
  return execFileSync('unzip', ['-p', archive, entry], { encoding: 'utf8', maxBuffer: 2 * 1024 * 1024 });
}

// 1. Verify stress EPUB integrity (must remain untouched).
const stressBytes = fs.readFileSync(stressPath);
const stressSha = crypto.createHash('sha256').update(stressBytes).digest('hex');
assert.equal(stressSha, EXPECTED_STRESS_SHA256, `Stress EPUB SHA-256 changed: ${stressSha}`);
pass(`Stress EPUB unchanged (${stressBytes.length} bytes, sha256=${stressSha})`);

// 2. Extract actual c03 markup & stylesheets read-only.
const c03Xhtml = unzipText(stressPath, 'OEBPS/Text/c03.xhtml');
const commonCss = unzipText(stressPath, 'OEBPS/Styles/common.css');
const numbersCss = unzipText(stressPath, 'OEBPS/Styles/numbers.css');

assert.match(c03Xhtml, /<body\s+class="index">/);
assert.match(numbersCss, /body\.index\s*\{\s*padding\s*:\s*0\s*!important\s*;\s*\}/);
assert.doesNotMatch(c03Xhtml, /epub:type\s*=\s*"[^"]*\btoc\b/);
assert.doesNotMatch(c03Xhtml, /role\s*=\s*"[^"]*\bdoc-toc\b/);
pass('Extracted actual c03.xhtml (body.index, non-semantic numeric <nav>) and CSS');

// Parse exact body class, heading, nav links, and destination paragraphs from c03.xhtml.
const navMatch = c03Xhtml.match(/<nav\b([^>]*)>([\s\S]*?)<\/nav>/i);
assert.ok(navMatch, 'Expected <nav> inside c03.xhtml');
const navAttrStr = navMatch[1];
const navInner = navMatch[2];
const c03Links = [...navInner.matchAll(/<a\b([^>]*)>([\s\S]*?)<\/a>/gi)].map(m => {
  const href = (m[1].match(/href="([^"]*)"/i) || [])[1] || '';
  const cls = (m[1].match(/class="([^"]*)"/i) || [])[1] || '';
  return { href, class: cls, text: m[2].replace(/<[^>]+>/g, '') };
});
assert.equal(c03Links.length, 120, `Expected 120 links in c03, found ${c03Links.length}`);
for (let i = 0; i < 120; i++) {
  assert.equal(c03Links[i].text, String(i + 1));
  assert.equal(c03Links[i].href, `#n${String(i + 1).padStart(3, '0')}`);
}
const c03HeadingMatch = c03Xhtml.match(/<h1>([\s\S]*?)<\/h1>/i);
assert.ok(c03HeadingMatch, 'Expected <h1> inside c03.xhtml');
const c03Paragraphs = [...c03Xhtml.matchAll(/<p(?:\s+id="([^"]*)")?>([\s\S]*?)<\/p>/gi)].map(m => ({
  id: m[1] || '',
  text: m[2].replace(/<[^>]+>/g, '')
}));
assert.ok(c03Paragraphs.some(p => p.id === 'n001'), 'Expected #n001 destination paragraph');
assert.ok(c03Paragraphs.some(p => p.id === 'n120'), 'Expected #n120 destination paragraph');
assert.ok(c03Paragraphs.some(p => p.text.includes('END MARKER 03.')), 'Expected END MARKER 03.');
pass(`Parsed all 120 links (1..120 -> #n001..#n120), <h1>, and ${c03Paragraphs.length} <p> blocks from c03.xhtml`);

// Minimal faithful CSS/DOM layout harness running the real reader-compatibility.js.
function parsePx(raw) {
  if (!raw || typeof raw !== 'string') return 0;
  const m = raw.trim().match(/^(-?\d+(?:\.\d+)?)px$/i);
  return m ? parseFloat(m[1]) : 0;
}

function makeStyle() {
  const map = new Map();
  return {
    setProperty(k, v, p = '') { map.set(String(k).toLowerCase(), { value: String(v), priority: p || '' }); },
    getPropertyValue(k) { return map.get(String(k).toLowerCase())?.value || ''; },
    getPropertyPriority(k) { return map.get(String(k).toLowerCase())?.priority || ''; },
    removeProperty(k) { map.delete(String(k).toLowerCase()); },
    _entries() { return [...map.entries()]; }
  };
}

function parseAttrString(str) {
  const out = {};
  for (const m of str.matchAll(/([a-zA-Z0-9:_-]+)\s*=\s*"([^"]*)"/g)) {
    out[m[1]] = m[2];
  }
  return out;
}

function createHarness({
  viewport = VIEWPORT_WIDTH,
  bodyAttrs = { class: 'index' },
  bodyBaseCss = {},
  initialInlineBodyPadding = null,
  fontSizePx = 16,
  navAttrs = parseAttrString(navAttrStr),
  links = c03Links,
  navExtraText = '',
  headingText = c03HeadingMatch[1],
  paragraphs = c03Paragraphs,
  extraChild = null
} = {}) {
  const head = {
    tagName: 'HEAD',
    children: [],
    childNodes: [],
    appendChild(c) {
      this.children.push(c);
      this.childNodes.push(c);
      c.parentNode = this;
      if (c.id) elementsById.set(c.id, c);
      return c;
    }
  };
  const elementsById = new Map();

  function makeElement(tag, attrs = {}, baseCss = {}) {
    const attrMap = new Map(Object.entries(attrs));
    const style = makeStyle();
    const el = {
      tagName: tag.toUpperCase(),
      id: attrs.id || '',
      style,
      baseCss: { ...baseCss },
      children: [],
      childNodes: [],
      parentNode: null,
      parentElement: null,
      ownerDocument: null,
      _ownText: '',
      _classSet() {
        return new Set(String(attrMap.get('class') || '').trim().split(/\s+/).filter(Boolean));
      },
      classList: {
        contains(name) { return el._classSet().has(name); },
        add(name) { const s = el._classSet(); s.add(name); attrMap.set('class', [...s].join(' ')); },
        remove(name) { const s = el._classSet(); s.delete(name); attrMap.set('class', [...s].join(' ')); }
      },
      getAttribute(name) {
        if (attrMap.has(name)) return attrMap.get(name);
        return null;
      },
      getAttributeNS(ns, local) {
        if (ns === 'http://www.idpf.org/2007/ops' && attrMap.has(`epub:${local}`)) {
          return attrMap.get(`epub:${local}`);
        }
        return null;
      },
      setAttribute(name, value) {
        attrMap.set(name, String(value));
        if (name === 'id') {
          el.id = String(value);
          elementsById.set(el.id, el);
        }
      },
      hasAttribute(name) { return attrMap.has(name); },
      removeAttribute(name) { attrMap.delete(name); },
      appendChild(child) {
        child.parentNode = el;
        child.parentElement = el;
        child.ownerDocument = el.ownerDocument;
        el.children.push(child);
        el.childNodes.push(child);
        if (child.id) elementsById.set(child.id, child);
        return child;
      },
      get textContent() {
        if (el.children.length === 0) return el._ownText;
        return el._ownText + el.children.map(c => c.textContent).join('');
      },
      set textContent(v) {
        el._ownText = String(v);
        el.children = [];
        el.childNodes = [];
      },
      matches(sel) {
        sel = sel.trim();
        if (sel === 'nav') return el.tagName === 'NAV';
        if (sel === 'ol' || sel === 'ul') return el.tagName === sel.toUpperCase();
        if (sel === 'a[href]') return el.tagName === 'A' && attrMap.has('href');
        if (sel.startsWith('a[')) {
          const attr = sel.slice(2, -1);
          return el.tagName === 'A' && attrMap.has(attr);
        }
        if (sel === '[role~="doc-toc"]') {
          return String(attrMap.get('role') || '').split(/\s+/).includes('doc-toc');
        }
        if (sel === '[epub\\:type]') return attrMap.has('epub:type');
        if (sel === 'h1') return el.tagName === 'H1';
        if (sel === 'p') return el.tagName === 'P';
        if (sel === 'table' || sel === 'pre' || sel === 'blockquote') return el.tagName === sel.toUpperCase();
        return false;
      },
      querySelectorAll(selector) {
        const parts = selector.split(',').map(s => s.trim()).filter(Boolean);
        const found = [];
        function walk(node) {
          for (const ch of node.children) {
            if (parts.some(p => ch.matches(p))) found.push(ch);
            walk(ch);
          }
        }
        walk(el);
        return found;
      },
      querySelector(selector) {
        return el.querySelectorAll(selector)[0] || null;
      }
    };
    if (el.id) elementsById.set(el.id, el);
    return el;
  }

  function computedOf(el) {
    const base = el.baseCss || {};
    const pick = (cssProp, jsProp, fallback) => {
      const inlineVal = el.style.getPropertyValue(cssProp);
      if (inlineVal) return inlineVal;
      if (base[jsProp] !== undefined) return base[jsProp];
      if (base[cssProp] !== undefined) return base[cssProp];
      return fallback;
    };
    return {
      writingMode: pick('writing-mode', 'writingMode', 'horizontal-tb'),
      direction: pick('direction', 'direction', el.getAttribute('dir') || 'ltr'),
      boxSizing: pick('box-sizing', 'boxSizing', 'content-box'),
      paddingLeft: pick('padding-left', 'paddingLeft', '0px'),
      paddingRight: pick('padding-right', 'paddingRight', '0px'),
      paddingTop: pick('padding-top', 'paddingTop', '0px'),
      paddingBottom: pick('padding-bottom', 'paddingBottom', '0px'),
      borderLeftWidth: pick('border-left-width', 'borderLeftWidth', '0px'),
      borderRightWidth: pick('border-right-width', 'borderRightWidth', '0px'),
      marginLeft: pick('margin-left', 'marginLeft', '0px'),
      marginRight: pick('margin-right', 'marginRight', '0px'),
      columnCount: pick('column-count', 'columnCount', 'auto'),
      width: pick('width', 'width', 'auto'),
      minWidth: pick('min-width', 'minWidth', '0px'),
      fontSize: pick('font-size', 'fontSize', `${fontSizePx}px`),
      color: pick('color', 'color', 'rgb(17, 17, 17)'),
      backgroundColor: pick('background-color', 'backgroundColor', 'rgba(0, 0, 0, 0)'),
      backgroundImage: 'none',
      display: pick('display', 'display', 'block'),
      position: pick('position', 'position', 'static'),
      overflowX: pick('overflow-x', 'overflowX', 'visible'),
      overflowY: pick('overflow-y', 'overflowY', 'visible'),
      listStyleType: pick('list-style-type', 'listStyleType', 'decimal'),
      listStylePosition: pick('list-style-position', 'listStylePosition', 'outside')
    };
  }

  function bodyBox() {
    const cs = computedOf(body);
    const padL = parsePx(cs.paddingLeft);
    const padR = parsePx(cs.paddingRight);
    const isContentBox = cs.boxSizing === 'content-box';
    const outerWidth = isContentBox ? viewport + padL + padR : viewport;
    const innerLeft = padL;
    const innerWidth = Math.max(0, outerWidth - padL - padR);
    return { left: 0, right: outerWidth, width: outerWidth, innerLeft, innerRight: innerLeft + innerWidth, innerWidth };
  }

  const docElement = {
    tagName: 'HTML',
    clientWidth: viewport,
    clientHeight: 800,
    get scrollWidth() { return Math.max(viewport, bodyBox().width); },
    style: makeStyle(),
    getAttribute() { return null; },
    setAttribute() {},
    removeAttribute() {},
    classList: { contains() { return false; } }
  };

  const body = makeElement('body', bodyAttrs, {
    boxSizing: 'content-box',
    paddingLeft: '0px',
    paddingRight: '0px',
    paddingTop: '0px',
    paddingBottom: '0px',
    fontSize: `${fontSizePx}px`,
    backgroundColor: 'rgb(255, 255, 255)',
    color: 'rgb(17, 17, 17)',
    ...bodyBaseCss
  });
  body.ownerDocument = null;
  if (initialInlineBodyPadding) {
    for (const [k, [v, p]] of Object.entries(initialInlineBodyPadding)) {
      body.style.setProperty(k, v, p);
    }
  }

  const doc = {
    documentElement: docElement,
    head,
    body,
    getElementById(id) { return elementsById.get(id) || null; },
    createElement(tag) {
      const el = makeElement(tag);
      el.ownerDocument = doc;
      return el;
    },
    createRange() {
      let target = null;
      return {
        selectNodeContents(node) { target = node; },
        getClientRects() {
          if (!target) return [];
          const metrics = linkMetrics(target);
          return metrics.lineRects;
        }
      };
    }
  };
  body.ownerDocument = doc;

  function linkMetrics(el) {
    const cs = computedOf(el);
    const fs = parsePx(cs.fontSize) || fontSizePx;
    const text = el.textContent.trim();
    // Conservative monospace-like digit width (~0.6em per glyph).
    const textW = text.length * fs * 0.62;
    const padL = parsePx(cs.paddingLeft);
    const padR = parsePx(cs.paddingRight);
    const brdL = parsePx(cs.borderLeftWidth);
    const brdR = parsePx(cs.borderRightWidth);
    const autoW = cs.width === 'auto';
    const rawContentW = autoW
      ? Math.max(textW, parsePx(cs.minWidth) - padL - padR - brdL - brdR)
      : parsePx(cs.width);
    const outerW = rawContentW + padL + padR + brdL + brdR;
    const overflows = !autoW && textW > rawContentW + 1;
    const lineCount = overflows ? 2 : 1;
    const lineRects = Array.from({ length: lineCount }, () => ({
      width: overflows ? textW : Math.min(textW, rawContentW),
      height: fs * 1.4
    }));
    return { outerW, innerW: rawContentW, textW, overflows, lineCount, lineRects, height: fs * 2 };
  }

  body.getBoundingClientRect = () => {
    const b = bodyBox();
    return { left: b.left, right: b.right, width: b.width, top: 0, height: 1200, bottom: 1200 };
  };
  Object.defineProperty(body, 'scrollWidth', { get() { return bodyBox().width; } });
  Object.defineProperty(body, 'clientWidth', { get() { return bodyBox().width; } });

  const h1 = makeElement('h1', {}, { display: 'block', fontSize: `${fontSizePx * 1.4}px` });
  h1._ownText = headingText;
  h1.getBoundingClientRect = () => {
    const b = bodyBox();
    return { left: b.innerLeft, right: b.innerRight, width: b.innerWidth, top: 0, height: 36, bottom: 36 };
  };
  body.appendChild(h1);

  let nav = null;
  if (links !== null) {
    nav = makeElement('nav', navAttrs, {
      display: 'block',
      borderLeftWidth: '1px',
      borderRightWidth: '1px'
    });
    if (navExtraText) nav._ownText = navExtraText;
    nav.getBoundingClientRect = () => {
      const b = bodyBox();
      return { left: b.innerLeft, right: b.innerRight, width: b.innerWidth, top: 40, height: 300, bottom: 340 };
    };
    for (const item of links) {
      const a = makeElement('a', { class: item.class || '', href: item.href }, {
        display: 'inline-block',
        width: `${(1.58 * fontSizePx).toFixed(2)}px`,
        paddingLeft: `${(1.02 * fontSizePx).toFixed(2)}px`,
        paddingRight: '0px',
        borderLeftWidth: '1px',
        borderRightWidth: '1px',
        fontSize: `${fontSizePx}px`,
        boxSizing: 'content-box'
      });
      a._ownText = item.text;
      a.getBoundingClientRect = () => {
        const m = linkMetrics(a);
        const b = bodyBox();
        return { left: b.innerLeft + 1, right: b.innerLeft + 1 + m.outerW, width: m.outerW, top: 42, height: m.height, bottom: 42 + m.height };
      };
      Object.defineProperty(a, 'scrollWidth', { get() { const m = linkMetrics(a); return Math.max(m.outerW, m.textW + parsePx(computedOf(a).paddingLeft)); } });
      Object.defineProperty(a, 'clientWidth', { get() { return linkMetrics(a).outerW; } });
      nav.appendChild(a);
    }
    body.appendChild(nav);
  }

  const pEls = [];
  for (const p of paragraphs) {
    const pEl = makeElement('p', p.id ? { id: p.id } : {}, { display: 'block', fontSize: `${fontSizePx}px` });
    pEl._ownText = p.text;
    pEl.getBoundingClientRect = () => {
      const b = bodyBox();
      return { left: b.innerLeft, right: b.innerRight, width: b.innerWidth, top: 360, height: 24, bottom: 384 };
    };
    body.appendChild(pEl);
    pEls.push(pEl);
  }

  if (extraChild) {
    extraChild(makeElement, body, bodyBox);
  }

  const sandbox = {
    window: null,
    document: doc,
    innerWidth: viewport,
    innerHeight: 800,
    getComputedStyle(el) { return computedOf(el); },
    addEventListener() {},
    removeEventListener() {},
    requestAnimationFrame(fn) { fn(); return 1; },
    cancelAnimationFrame() {},
    setTimeout,
    clearTimeout,
    console
  };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(compatCode, sandbox, { filename: 'reader-compatibility.js' });

  return { sandbox, doc, head, body, h1, nav, pEls, bodyBox, computedOf, linkMetrics };
}

// 3. Test actual c03 in Flow mode with body.index { padding: 0 !important; } and content-box.
{
  const h = createHarness({ fontSizePx: 16 });
  const before = h.bodyBox();
  assert.equal(before.innerLeft, 0);
  assert.equal(before.innerRight, VIEWPORT_WIDTH);

  assert.equal(h.sandbox.LexiCompat._pure.isDenseNumericNav(h.nav), true);
  assert.equal(h.sandbox.LexiCompat._pure.hasDenseNumericNav(h.body), true);
  const targets = h.sandbox.LexiCompat._pure.flowTocTargets(h.body);
  assert.equal(targets.length, 1);
  assert.strictEqual(targets[0], h.body);

  const flowCfg = { flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false };
  h.sandbox.LexiCompat.apply(flowCfg);

  const after = h.bodyBox();
  assert.equal(after.innerLeft, 28, `Expected left margin 28px, got ${after.innerLeft}`);
  assert.equal(VIEWPORT_WIDTH - after.innerRight, 37, `Expected right margin 37px, got ${VIEWPORT_WIDTH - after.innerRight}`);
  assert.equal(h.body.style.getPropertyValue('padding-left'), '28px');
  assert.equal(h.body.style.getPropertyPriority('padding-left'), 'important');
  assert.equal(h.body.style.getPropertyValue('padding-right'), '37px');
  assert.equal(h.body.style.getPropertyPriority('padding-right'), 'important');
  assert.equal(h.body.style.getPropertyValue('box-sizing'), 'border-box');
  assert.equal(h.body.style.getPropertyPriority('box-sizing'), 'important');
  assert.equal(h.doc.documentElement.scrollWidth, VIEWPORT_WIDTH, 'No horizontal overflow expected');
  assert.equal(h.body.style.getPropertyValue('column-count'), '', 'Must not force column-count');

  // Verify heading, <nav>, AND all <p> destination blocks below respect safe margins.
  for (const el of [h.h1, h.nav, ...h.pEls]) {
    const r = el.getBoundingClientRect();
    assert.ok(r.left >= 28, `${el.tagName} left edge ${r.left} < 28`);
    assert.ok(r.right <= VIEWPORT_WIDTH - 37, `${el.tagName} right edge ${r.right} > ${VIEWPORT_WIDTH - 37}`);
  }

  // Verify all 120 link labels remain intact, href unchanged, marked, and readable (no overflow/wrap).
  const links = h.nav.querySelectorAll('a[href]');
  assert.equal(links.length, 120);
  const compatStyle = h.doc.getElementById('lexi-compat-style');
  assert.ok(compatStyle && compatStyle.textContent.includes('white-space:nowrap!important'));
  for (let i = 0; i < 120; i++) {
    const a = links[i];
    assert.equal(a.textContent, String(i + 1));
    assert.equal(a.getAttribute('href'), `#n${String(i + 1).padStart(3, '0')}`);
    assert.equal(a.hasAttribute('data-lexi-number-link'), true);
    const m = h.linkMetrics(a);
    assert.equal(m.overflows, false, `Link ${i + 1} still overflows: width=${m.innerW} text=${m.textW}`);
    assert.equal(m.lineCount, 1, `Link ${i + 1} wrapped across ${m.lineCount} lines`);
    assert.ok(m.outerW > 0 && m.height > 0, `Link ${i + 1} must be tappable`);
  }
  pass('c03 Flow mode restores 28px/37px margins across h1, nav, and all <p> blocks; all 120 links readable & unchanged');

  // Idempotent repeat apply.
  h.sandbox.LexiCompat.apply(flowCfg);
  assert.deepEqual(h.bodyBox(), after);
  pass('Repeated Flow apply() is idempotent');

  // Flow -> Paged -> Flow cycle.
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: true });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  assert.equal(h.body.style.getPropertyValue('padding-right'), '');
  assert.equal(h.body.style.getPropertyValue('box-sizing'), '');
  assert.equal(h.bodyBox().innerLeft, 0);
  for (let i = 0; i < 120; i++) {
    assert.equal(links[i].style.getPropertyValue('width'), '');
    assert.equal(links[i].style.getPropertyValue('min-width'), '');
  }
  h.sandbox.LexiCompat.apply(flowCfg);
  const backToFlow = h.bodyBox();
  assert.deepEqual(backToFlow, after);
  for (let i = 0; i < 120; i++) {
    assert.equal(h.linkMetrics(links[i]).overflows, false);
  }
  pass('Flow -> Paged -> Flow restores exact publisher styles in Paged and reapplies safe margins in Flow');

  // Minimum floor (0px user margin -> 16px safe gutter).
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 0, flowTocMarginRightPx: 0, isPaged: false });
  assert.equal(h.bodyBox().innerLeft, 16);
  assert.equal(VIEWPORT_WIDTH - h.bodyBox().innerRight, 16);
  pass('Zero user margin enforces 16px minimum safe gutter on c03');
}

// 4. Negative controls & edge cases.
{
  // Unrelated wide <ol> elsewhere must NOT suppress body gutter repair for dense numeric <nav>.
  const h = createHarness({
    extraChild(makeElement, body) {
      const ol = makeElement('ol', {}, { listStyleType: 'decimal', listStylePosition: 'outside', fontSize: '16px' });
      const li = makeElement('li', {}, { listStyleType: 'decimal', listStylePosition: 'outside', fontSize: '16px', paddingLeft: '56px' });
      const a = makeElement('a', { href: '#other' }, {});
      a._ownText = 'Other list entry';
      li.getBoundingClientRect = () => ({ left: 56, right: 350, width: 294, top: 600, height: 24, bottom: 624 });
      a.getBoundingClientRect = () => ({ left: 56, right: 200, width: 144, top: 600, height: 24, bottom: 624 });
      li.appendChild(a);
      ol.appendChild(li);
      body.appendChild(ol);
    }
  });
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.bodyBox().innerLeft, 28);
  assert.equal(VIEWPORT_WIDTH - h.bodyBox().innerRight, 37);
  pass('Unrelated indented <ol> does not suppress numeric-index gutter repair');
}

{
  // Already wider publisher padding is preserved untouched.
  const h = createHarness({
    bodyBaseCss: { boxSizing: 'border-box', paddingLeft: '48px', paddingRight: '52px' }
  });
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  assert.equal(h.body.style.getPropertyValue('padding-right'), '');
  pass('Wider publisher padding (48px/52px) preserved untouched');
}

{
  // Vertical chapter skips Flow TOC gutter repair entirely.
  const h = createHarness({
    bodyBaseCss: { writingMode: 'vertical-rl' }
  });
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  assert.equal(h.body.style.getPropertyValue('padding-right'), '');
  pass('Vertical writing-mode chapter skips Flow TOC gutter repair');
}

{
  // Ordinary prose chapter without <nav> is untouched.
  const h = createHarness({ bodyAttrs: {}, links: null });
  assert.equal(h.sandbox.LexiCompat._pure.hasDenseNumericNav(h.body), false);
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  assert.equal(h.body.style.getPropertyValue('padding-right'), '');
  pass('Ordinary prose chapter untouched');
}

{
  // Short numeric <nav> (10 links < 12 threshold) is untouched.
  const shortLinks = Array.from({ length: 10 }, (_, i) => ({ href: `#p${i + 1}`, text: String(i + 1) }));
  const h = createHarness({ bodyAttrs: {}, links: shortLinks });
  assert.equal(h.sandbox.LexiCompat._pure.isDenseNumericNav(h.nav), false);
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  pass('Short numeric <nav> (< 12 links) untouched');
}

{
  // Prose-heavy <nav> with numeric links is untouched.
  const fifteen = Array.from({ length: 15 }, (_, i) => ({ href: `#p${i + 1}`, text: String(i + 1) }));
  const h = createHarness({
    bodyAttrs: {},
    links: fifteen,
    navExtraText: 'See the following chapter notes and extended commentary for additional reading context across this section.'
  });
  assert.equal(h.sandbox.LexiCompat._pure.isDenseNumericNav(h.nav), false);
  h.sandbox.LexiCompat.apply({ flowTocMarginLeftPx: 28, flowTocMarginRightPx: 37, isPaged: false });
  assert.equal(h.body.style.getPropertyValue('padding-left'), '');
  pass('Prose-heavy <nav> untouched');
}

{
  // Existing semantic TOC <nav epub:type="toc"> stays on semantic TOC path (never double-targeted).
  const h = createHarness({
    bodyAttrs: {},
    navAttrs: { 'epub:type': 'toc' }
  });
  assert.equal(h.sandbox.LexiCompat._pure.isDenseNumericNav(h.nav), false);
  const semanticTargets = h.sandbox.LexiCompat._pure.flowTocTargets(h.body);
  assert.equal(semanticTargets.length, 1);
  assert.strictEqual(semanticTargets[0], h.nav);
  pass('Semantic epub:type="toc" stays on semantic nav path');
}

console.log(`\nALL ${passed} c03 Flow TOC regression checks passed.`);
