#!/usr/bin/env node
// Phase 5 verification: Optional horizontal layout for vertical chapters.
// Exercises reader-compatibility.js and paged-engine.js against actual c09, c10, and c11
// declarations from dev-epubs/LexiVoice-Reader-Compatibility-Stress.epub (read-only).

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
const pagedCode = fs.readFileSync(path.join(root, 'app/src/main/assets/paged-engine.js'), 'utf8');

const EXPECTED_STRESS_SHA256 = 'e9b41516189bd01d59badc5104ad6440b985c2dccaa5dfb2cac8b795186e1ba2';

let failures = 0;
function pass(msg) { console.log('PASS:', msg); }
function fail(msg, detail) {
  failures++;
  console.error('FAIL:', msg, detail !== undefined ? detail : '');
}
function check(cond, msg, detail) {
  if (cond) pass(msg);
  else fail(msg, detail);
}

function unzipText(archive, entry) {
  return execFileSync('unzip', ['-p', archive, entry], { encoding: 'utf8', maxBuffer: 2 * 1024 * 1024 });
}

// 1. Verify stress EPUB is unmodified.
const stressBuf = fs.readFileSync(stressPath);
const stressSha = crypto.createHash('sha256').update(stressBuf).digest('hex');
assert.equal(stressSha, EXPECTED_STRESS_SHA256, `Stress EPUB SHA-256 mismatch: ${stressSha}`);
pass(`Stress EPUB unchanged (sha256=${stressSha})`);

const c09Xhtml = unzipText(stressPath, 'OEBPS/Text/c09.xhtml');
const c10Xhtml = unzipText(stressPath, 'OEBPS/Text/c10.xhtml');
const c11Xhtml = unzipText(stressPath, 'OEBPS/Text/c11.xhtml');
check(/<body[^>]*dir="rtl"/i.test(c09Xhtml), 'c09 actual XHTML has dir="rtl" root');
check(/<body[^>]*writing-mode\s*:\s*vertical-rl/i.test(c10Xhtml), 'c10 actual XHTML has vertical-rl root');
check(/<body\s*>/i.test(c11Xhtml), 'c11 actual XHTML has plain horizontal root');

function makeStyle() {
  const map = new Map();
  return {
    setProperty(k, v, p = '') { map.set(k, { value: String(v), priority: p || '' }); },
    getPropertyValue(k) { return map.get(k)?.value || ''; },
    getPropertyPriority(k) { return map.get(k)?.priority || ''; },
    removeProperty(k) { map.delete(k); }
  };
}

function createDocHarness({
  bodyAttrs = {},
  bodyCs = { writingMode: 'horizontal-tb', direction: 'ltr', backgroundColor: '#fff', color: '#111' },
  htmlCs = { writingMode: 'horizontal-tb', direction: 'ltr' },
  metas = [],
  pagedMode = false,
  scrollWidth = 1560,
  token = '501'
} = {}) {
  const byId = new Map();
  const makeEl = (tag, attrs = {}, cs = {}) => {
    const aMap = new Map(Object.entries(attrs));
    const el = {
      tagName: tag.toUpperCase(),
      id: attrs.id || '',
      className: attrs.class || '',
      textContent: attrs.textContent || '',
      children: [],
      childNodes: [],
      parentNode: null,
      parentElement: null,
      style: makeStyle(),
      scrollWidth: 390,
      clientWidth: 390,
      clientHeight: 700,
      _cs: Object.assign({ writingMode: 'horizontal-tb', direction: 'ltr', backgroundColor: '#ffffff', color: '#111111' }, cs),
      classList: {
        _set: new Set((attrs.class || '').split(/\s+/).filter(Boolean)),
        contains(c) { return this._set.has(c); },
        add(c) { this._set.add(c); },
        remove(c) { this._set.delete(c); }
      },
      hasAttribute(k) { return aMap.has(k); },
      getAttribute(k) { return aMap.has(k) ? aMap.get(k) : null; },
      setAttribute(k, v) { aMap.set(k, String(v)); },
      removeAttribute(k) { aMap.delete(k); },
      appendChild(c) {
        c.parentNode = el;
        c.parentElement = el;
        el.children.push(c);
        el.childNodes.push(c);
        if (c.id) byId.set(c.id, c);
        return c;
      },
      removeChild(c) {
        el.children = el.children.filter(x => x !== c);
        el.childNodes = el.childNodes.filter(x => x !== c);
        if (c.id && byId.get(c.id) === c) byId.delete(c.id);
        c.parentNode = null;
        c.parentElement = null;
        return c;
      },
      querySelectorAll(sel) {
        const out = [];
        const walk = (node) => {
          for (const ch of node.children) {
            if (sel === 'meta[name]') {
              if (ch.tagName === 'META' && ch.hasAttribute('name')) out.push(ch);
            } else if (sel === '.lexi-s[data-idx]' || sel === '.lexi-s') {
              if (ch.classList.contains('lexi-s') && ch.hasAttribute('data-idx')) out.push(ch);
            } else if (sel === '*' || sel.split(',').some(s => s.trim().toUpperCase() === ch.tagName)) {
              out.push(ch);
            }
            walk(ch);
          }
        };
        walk(el);
        return out;
      },
      querySelector(sel) {
        if (sel.includes('lexi-chapter-load')) return { getAttribute: () => token };
        return null;
      },
      getBoundingClientRect: () => ({ left: 0, top: 0, right: 390, bottom: 700, width: 390, height: 700 }),
      getClientRects: () => [{ left: 0, top: 0, right: 390, bottom: 700, width: 390, height: 700 }]
    };
    return el;
  };

  const head = makeEl('HEAD');
  for (const m of metas) {
    head.appendChild(makeEl('META', m));
  }
  const html = makeEl('HTML', {}, htmlCs);
  const body = makeEl('BODY', bodyAttrs, bodyCs);
  const sentenceEl = makeEl('SPAN', { class: 'lexi-s', 'data-idx': '0', textContent: 'Sentence zero.' });
  sentenceEl.getBoundingClientRect = () => ({ left: 100, top: 80, right: 200, bottom: 120, width: 100, height: 40 });
  sentenceEl.getClientRects = () => [{ left: 100, top: 80, right: 200, bottom: 120, width: 100, height: 40 }];
  body.appendChild(sentenceEl);
  body.scrollWidth = scrollWidth;
  html.appendChild(head);
  html.appendChild(body);

  let rawScrollLeft = 0;
  const maxScroll = Math.max(0, scrollWidth - 390);
  const isVrl = () => {
    const overridden = html.getAttribute('data-lexi-vertical-override') === 'horizontal' ||
      body.getAttribute('data-lexi-vertical-override') === 'horizontal';
    return !overridden && (body._cs.writingMode || '').toLowerCase() === 'vertical-rl';
  };
  const scroller = {
    clientWidth: 390,
    scrollWidth,
    scrollTop: 0,
    get scrollLeft() { return rawScrollLeft; },
    set scrollLeft(v) {
      rawScrollLeft = isVrl() ? Math.max(-maxScroll, Math.min(0, v)) : Math.max(0, Math.min(maxScroll, v));
    },
    scrollTo(o) {
      if (typeof o === 'object') { this.scrollLeft = o.left || 0; this.scrollTop = o.top || 0; }
    }
  };

  const axisEvents = [];
  const chapterAxisInfoEvents = [];
  const doc = {
    head,
    body,
    documentElement: html,
    scrollingElement: scroller,
    readyState: 'complete',
    createElement: (t) => makeEl(t),
    getElementById: (id) => byId.get(id) || head.children.find(c => c.id === id) || null,
    getElementsByName: () => [],
    querySelector: (sel) => {
      if (sel.includes('lexi-chapter-load')) return { getAttribute: () => token };
      if (sel.includes('.lexi-s[data-idx=')) return sentenceEl;
      return null;
    },
    querySelectorAll: (sel) => {
      if (sel === 'meta[name]') return head.querySelectorAll('meta[name]');
      if (sel === '.lexi-s') return [sentenceEl];
      return body.querySelectorAll(sel);
    },
    addEventListener() {},
    removeEventListener() {},
    elementFromPoint: () => null,
    createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] })
  };

  const win = {
    document: doc,
    innerWidth: 390,
    innerHeight: 700,
    scrollX: 0,
    scrollY: 0,
    location: { href: 'http://localhost/chapter.xhtml' },
    __lexiPagedMode: pagedMode,
    addEventListener() {},
    removeEventListener() {},
    requestAnimationFrame: (cb) => { if (typeof cb === 'function') cb(); return 1; },
    cancelAnimationFrame() {},
    setTimeout: () => 1,
    clearTimeout() {},
    getComputedStyle: (el) => {
      if ((el === body || el === html) &&
        (el.getAttribute('data-lexi-vertical-override') === 'horizontal' ||
          html.getAttribute('data-lexi-vertical-override') === 'horizontal')) {
        return Object.assign({}, el._cs, { writingMode: 'horizontal-tb' });
      }
      return el._cs || { writingMode: 'horizontal-tb', direction: 'ltr' };
    },
    scrollTo(x, y) {
      if (typeof x === 'object') { scroller.scrollLeft = x.left || 0; scroller.scrollTop = x.top || 0; }
      else { scroller.scrollLeft = x || 0; scroller.scrollTop = y || 0; }
    },
    LexiBridge: {
      onRendererAxisChanged: (ax, rend, tok) => axisEvents.push({ ax, rend, tok }),
      onChapterAxisInfo: (naturalAxis, effectiveAxis, overrideActive, isFixedLayout, tok) =>
        chapterAxisInfoEvents.push({ naturalAxis, effectiveAxis, overrideActive, isFixedLayout, tok }),
      onLogicalScrollChanged() {},
      onPagedPositionChanged() {},
      onChapterBoundaryRequested() {},
      onPageBoundaryReached() {},
      onPageTurnCommitted() {}
    }
  };
  win.window = win;
  vm.runInNewContext(compatCode, win, { filename: 'reader-compatibility.js' });
  vm.runInNewContext(pagedCode, win, { filename: 'paged-engine.js' });
  return { win, doc, head, html, body, scroller, axisEvents, chapterAxisInfoEvents, setToken: (t) => { token = t; } };
}

// 2. Test natural c10 vertical-rl chapter with horizontalForVerticalChapters = true (default),
//    live toggle OFF -> vertical, and live toggle ON -> horizontal again.
{
  const h = createDocHarness({
    bodyAttrs: { style: 'writing-mode:vertical-rl;' },
    bodyCs: { writingMode: 'vertical-rl', direction: 'ltr', backgroundColor: '#fff', color: '#111' },
    pagedMode: true,
    token: '910'
  });

  h.win.LexiCompat.apply({ readingMode: 'PAGED', horizontalForVerticalChapters: true });
  h.win.LexiPaged.configure({ marginPx: 20, pageAnimation: 'CURL_SHADOW' });
  h.win.LexiPaged.recalc(0);

  let stCompat = h.win.LexiCompat.getState();
  let stPaged = h.win.LexiPaged.getState();
  const styleEl = h.doc.getElementById('lexi-horiz-for-vertical-style');
  const cssText = styleEl ? styleEl.textContent : '';

  check(stCompat.naturalAxis === 'vertical-rl', 'c10 naturalAxis reported as vertical-rl', stCompat);
  check(stCompat.axis === 'horizontal-ltr', 'c10 effective axis overridden to horizontal-ltr when enabled', stCompat);
  check(stCompat.horizontalOverrideActive === true, 'c10 horizontalOverrideActive is true when enabled', stCompat);
  check(stCompat.verticalActive === false, 'c10 vertical scroller deactivated under horizontal override', stCompat);
  check(stPaged.effectiveRenderer === 'HORIZONTAL_PAGED', 'c10 uses HORIZONTAL_PAGED under override', stPaged);
  check(h.body.getAttribute('data-lexi-vertical-override') === 'horizontal', 'body data-lexi-vertical-override="horizontal" applied');
  check(cssText.includes(':not(rt):not(rp):not(svg):not(svg *)'), 'override CSS preserves ruby (<rt>,<rp>) and SVG descendants');
  check(!cssText.includes('direction:') && !cssText.includes('color:') && !cssText.includes('font-family:'),
    'override CSS never strips direction, colors, or publisher font rules');

  // Toggle OFF -> revert to original vertical-rl
  h.win.LexiCompat.apply({ readingMode: 'PAGED', horizontalForVerticalChapters: false });
  h.win.LexiPaged.recalc(0);
  stCompat = h.win.LexiCompat.getState();
  stPaged = h.win.LexiPaged.getState();

  check(stCompat.naturalAxis === 'vertical-rl', 'c10 reverted keeps naturalAxis=vertical-rl', stCompat);
  check(stCompat.axis === 'vertical-rl', 'c10 reverted restores effective axis=vertical-rl', stCompat);
  check(stCompat.horizontalOverrideActive === false, 'c10 reverted sets horizontalOverrideActive=false', stCompat);
  check(stCompat.verticalActive === true, 'c10 reverted activates LOGICAL_SCROLLER_X', stCompat);
  check(stPaged.effectiveRenderer === 'LOGICAL_SCROLLER_X', 'c10 reverted reports LOGICAL_SCROLLER_X renderer', stPaged);
  check(h.body.getAttribute('data-lexi-vertical-override') === null, 'body override attribute cleanly removed on revert');
  check(h.doc.getElementById('lexi-horiz-for-vertical-style') === null, 'override stylesheet removed on revert');

  // Capture anchor while vertical, then toggle ON -> horizontal
  h.win.LexiPaged.captureStyleAnchor();
  const anchor = h.win.LexiPaged._internal.styleAnchor;
  check(Boolean(anchor && anchor.fromVertical === true && anchor.element), 'captureStyleAnchor preserves vertical sentence anchor', anchor);
  h.win.LexiCompat.apply({ readingMode: 'PAGED', horizontalForVerticalChapters: true });
  h.win.LexiPaged.recalc();
  stCompat = h.win.LexiCompat.getState();
  check(stCompat.axis === 'horizontal-ltr' && stCompat.horizontalOverrideActive === true && !stCompat.verticalActive,
    'toggling horizontalForVerticalChapters back ON re-enables horizontal layout', stCompat);
}

// 3. Verify chapter transitions in BOTH directions:
//    c09 (horizontal-rtl) -> c10 (vertical-rl with override ON) -> c11 (horizontal-ltr)
//    and c11 -> c10 -> c09, ensuring no attribute/style leakage across chapters.
{
  const sequence = [
    { name: 'c09-forward', token: '1009', attrs: { dir: 'rtl' }, cs: { writingMode: 'horizontal-tb', direction: 'rtl' }, expNat: 'horizontal-rtl', expEff: 'horizontal-rtl', expOvr: false },
    { name: 'c10-forward', token: '1010', attrs: { style: 'writing-mode:vertical-rl;' }, cs: { writingMode: 'vertical-rl', direction: 'ltr' }, expNat: 'vertical-rl', expEff: 'horizontal-ltr', expOvr: true },
    { name: 'c11-forward', token: '1011', attrs: {}, cs: { writingMode: 'horizontal-tb', direction: 'ltr' }, expNat: 'horizontal-ltr', expEff: 'horizontal-ltr', expOvr: false },
    { name: 'c10-reverse', token: '1012', attrs: { style: 'writing-mode:vertical-rl;' }, cs: { writingMode: 'vertical-rl', direction: 'ltr' }, expNat: 'vertical-rl', expEff: 'horizontal-ltr', expOvr: true },
    { name: 'c09-reverse', token: '1013', attrs: { dir: 'rtl' }, cs: { writingMode: 'horizontal-tb', direction: 'rtl' }, expNat: 'horizontal-rtl', expEff: 'horizontal-rtl', expOvr: false }
  ];

  for (const step of sequence) {
    const h = createDocHarness({
      bodyAttrs: step.attrs,
      bodyCs: step.cs,
      pagedMode: false,
      token: step.token
    });
    h.win.LexiCompat.apply({ readingMode: 'SCROLL', horizontalForVerticalChapters: true });
    const st = h.win.LexiCompat.getState();
    const info = h.chapterAxisInfoEvents.at(-1);
    check(
      st.naturalAxis === step.expNat && st.axis === step.expEff && st.horizontalOverrideActive === step.expOvr &&
        info?.naturalAxis === step.expNat && info?.effectiveAxis === step.expEff && info?.overrideActive === step.expOvr &&
        info?.tok === step.token,
      `${step.name}: natural=${step.expNat}, effective=${step.expEff}, override=${step.expOvr}`,
      { st, info }
    );
    if (!step.expOvr) {
      check(
        h.body.getAttribute('data-lexi-vertical-override') === null &&
          h.html.getAttribute('data-lexi-vertical-override') === null &&
          h.doc.getElementById('lexi-horiz-for-vertical-style') === null,
        `${step.name}: zero vertical-override attributes/styles on horizontal/RTL chapter`
      );
    }
  }
}

// 4. Verify Fixed-Layout vertical chapter stays untouched even when horizontalForVerticalChapters = true.
{
  const h = createDocHarness({
    bodyAttrs: { style: 'writing-mode:vertical-rl;' },
    bodyCs: { writingMode: 'vertical-rl', direction: 'ltr', backgroundColor: '#fff', color: '#111' },
    metas: [
      { name: 'rendition:layout', content: 'pre-paginated' },
      { name: 'viewport', content: 'width=1200, height=1600' }
    ],
    pagedMode: true,
    token: '1200'
  });
  h.win.LexiCompat.apply({ readingMode: 'PAGED', horizontalForVerticalChapters: true });
  const st = h.win.LexiCompat.getState();
  const info = h.chapterAxisInfoEvents.at(-1);
  check(
    st.isFixedLayout === true && st.naturalAxis === 'vertical-rl' && st.axis === 'vertical-rl' &&
      st.horizontalOverrideActive === false && st.verticalActive === true && info?.isFixedLayout === true,
    'Fixed-layout pre-paginated vertical chapter refuses horizontal override and stays vertical-rl',
    { st, info }
  );
}

console.log(failures === 0 ? 'Phase 5 JS toggle verification: all checks passed' : `Phase 5 JS toggle verification: ${failures} failed`);
process.exit(failures === 0 ? 0 : 1);
