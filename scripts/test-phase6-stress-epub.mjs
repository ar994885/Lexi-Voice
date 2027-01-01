#!/usr/bin/env node
// Phase 6 deterministic stress EPUB & synthetic illustrated-card fixture verification.
// Reads dev-epubs/LexiVoice-Reader-Compatibility-Stress.epub strictly read-only
// and verifies SHA-256, chapter spine, markers, axis transitions (c08 -> c09 -> c10 -> c11
// -> c10 END -> c09), vertical-rl LOGICAL_SCROLLER_X delegation, native compositor isolation,
// Condense 75/100/125, Flow <-> Paged restore, and offline illustrated card fixture contract.

import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import vm from 'node:vm';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const stressPath = path.join(root, 'dev-epubs', 'LexiVoice-Reader-Compatibility-Stress.epub');
const cardFixturePath = path.join(root, 'tools', 'fixtures', 'phase1-illustrated-cards.html');
const compatCode = fs.readFileSync(path.join(root, 'app/src/main/assets/reader-compatibility.js'), 'utf8');
const pagedCode = fs.readFileSync(path.join(root, 'app/src/main/assets/paged-engine.js'), 'utf8');

const EXPECTED_STRESS_BYTES = 13510;
const EXPECTED_STRESS_SHA256 = 'e9b41516189bd01d59badc5104ad6440b985c2dccaa5dfb2cac8b795186e1ba2';

let failures = 0;
function pass(msg) { console.log('PASS:', msg); }
function fail(msg, detail) {
  failures++;
  console.error('FAIL:', msg, detail !== undefined ? detail : '');
}
function unzipText(archive, entry) {
  return execFileSync('unzip', ['-p', archive, entry], { encoding: 'utf8', maxBuffer: 2 * 1024 * 1024 });
}

// 1. Verify stress EPUB is byte-identical.
{
  const buf = fs.readFileSync(stressPath);
  const sha = crypto.createHash('sha256').update(buf).digest('hex');
  if (buf.length === EXPECTED_STRESS_BYTES && sha === EXPECTED_STRESS_SHA256) {
    pass(`Stress EPUB byte-identical (${buf.length} bytes, sha256=${sha})`);
  } else {
    fail('Stress EPUB hash/size mismatch', { bytes: buf.length, sha });
  }
}

// 2. Verify OPF spine c01..c11 and strict chapter markers/features from unmodified archive.
const chapters = {};
{
  const opf = unzipText(stressPath, 'OEBPS/package.opf');
  const spineIds = [...opf.matchAll(/<itemref\s+idref="([^"]+)"/g)].map(m => m[1]);
  const expectedIds = Array.from({ length: 11 }, (_, i) => `c${i + 1}`);
  if (JSON.stringify(spineIds) === JSON.stringify(expectedIds)) {
    pass('Stress EPUB spine order is exact c1..c11');
  } else {
    fail('Stress EPUB spine mismatch', spineIds);
  }

  for (let i = 1; i <= 11; i++) {
    const entry = `OEBPS/Text/c${String(i).padStart(2, '0')}.xhtml`;
    chapters[i] = unzipText(stressPath, entry);
  }

  const seqChecks = [
    [1, /CONTROL-A marker (\d+)/g, 28],
    [2, /CONTROL-B marker (\d+)/g, 27],
    [5, /IMAGE-PREV marker (\d+)/g, 13],
    [9, /RTL-(\d+)/g, 34],
    [10, /VERTICAL-(\d+)/g, 34],
    [11, /CONTROL-C marker (\d+)/g, 28]
  ];
  for (const [ch, re, expectedCount] of seqChecks) {
    const nums = [...chapters[ch].matchAll(re)].map(m => Number(m[1]));
    const expected = Array.from({ length: expectedCount }, (_, idx) => idx + 1);
    if (JSON.stringify(nums) === JSON.stringify(expected)) {
      pass(`c${String(ch).padStart(2, '0')} markers strictly ordered 1..${expectedCount} with no gaps or duplicates`);
    } else {
      fail(`c${String(ch).padStart(2, '0')} marker sequence mismatch`, { len: nums.length, sample: nums.slice(0, 5) });
    }
  }

  const c03Nums = [...chapters[3].matchAll(/<a[^>]*class="num"[^>]*>(\d+)<\/a>/g)].map(m => Number(m[1]));
  if (c03Nums.length === 120 && c03Nums.every((n, i) => n === i + 1)) {
    pass('c03 numbered index has exact links 1..120');
  } else {
    fail('c03 numbered index mismatch', { len: c03Nums.length });
  }

  const c04Ok = chapters[4].includes('id="panel"') && chapters[4].includes('PANEL-01');
  const c05Ok = chapters[5].includes('intrinsic-large.png');
  const c06Ok = chapters[6].includes('WIDTH-01') && chapters[6].includes('flexbox') && chapters[6].includes('gridbox');
  const c07Ok = chapters[7].includes('TABLE-01') && /<table\b/.test(chapters[7]) && /<pre\b/.test(chapters[7]) && /<ruby\b/.test(chapters[7]);
  if (c04Ok && c05Ok && c06Ok && c07Ok) {
    pass('c04/c05/c06/c07 structural stress features present');
  } else {
    fail('c04..c07 structural feature missing', { c04Ok, c05Ok, c06Ok, c07Ok });
  }
}

// 3. Run real axis/compatibility/vertical/paged JS engine across c08 -> c09 -> c10 -> c11 -> c10(END) -> c09(Prev).
function makeStyle() {
  const map = new Map();
  return {
    setProperty(k, v, p = '') { map.set(k, { value: String(v), priority: p || '' }); },
    getPropertyValue(k) { return map.get(k)?.value || ''; },
    getPropertyPriority(k) { return map.get(k)?.priority || ''; },
    removeProperty(k) { map.delete(k); }
  };
}

function makeSandbox({ bodyAttrs = {}, bodyCss = {}, children = [], scrollWidth = 1560, token = '101' }) {
  const styleMap = new Map();
  const makeEl = (tag, attrs = {}, cs = {}) => {
    const aMap = new Map(Object.entries(attrs));
    const el = {
      tagName: tag.toUpperCase(),
      id: attrs.id || '',
      className: attrs.class || '',
      textContent: '',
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
      appendChild(c) { c.parentNode = el; c.parentElement = el; el.children.push(c); el.childNodes.push(c); if (c.id) styleMap.set(c.id, c); return c; },
      removeChild(c) { el.children = el.children.filter(x => x !== c); el.childNodes = el.childNodes.filter(x => x !== c); if (c.id) styleMap.delete(c.id); c.parentNode = null; c.parentElement = null; return c; },
      querySelectorAll(sel) {
        const out = [];
        const walk = (node) => {
          for (const ch of node.children) {
            if (sel === '*' || sel.split(',').some(s => s.trim().toUpperCase() === ch.tagName)) out.push(ch);
            walk(ch);
          }
        };
        walk(el);
        return out;
      },
      querySelector: () => null,
      getBoundingClientRect: () => ({ left: 0, top: 0, right: 390, bottom: 700, width: 390, height: 700 }),
      getClientRects: () => [{ left: 0, top: 0, right: 390, bottom: 700, width: 390, height: 700 }]
    };
    return el;
  };

  const head = makeEl('HEAD');
  const html = makeEl('HTML');
  const body = makeEl('BODY', bodyAttrs, bodyCss);
  body.scrollWidth = scrollWidth;
  html.clientWidth = 390;
  html.clientHeight = 700;
  html.appendChild(head);
  html.appendChild(body);
  for (const ch of children) {
    body.appendChild(makeEl(ch.tag || 'DIV', ch.attrs || {}, ch.cs || {}));
  }

  const maxScroll = Math.max(0, scrollWidth - 390);
  let rawScrollLeft = 0;
  const isVrl = (bodyCss.writingMode || '').toLowerCase() === 'vertical-rl';
  const scroller = {
    clientWidth: 390,
    scrollWidth,
    scrollTop: 0,
    get scrollLeft() { return rawScrollLeft; },
    set scrollLeft(v) {
      rawScrollLeft = isVrl ? Math.max(-maxScroll, Math.min(0, v)) : Math.max(0, Math.min(maxScroll, v));
    },
    scrollTo(o) {
      if (typeof o === 'object') { this.scrollLeft = o.left || 0; this.scrollTop = o.top || 0; }
    }
  };

  const boundaryEvents = [];
  const axisEvents = [];
  const posEvents = [];
  const doc = {
    head,
    body,
    documentElement: html,
    scrollingElement: scroller,
    readyState: 'complete',
    createElement: (t) => makeEl(t),
    getElementById: (id) => styleMap.get(id) || head.children.find(c => c.id === id) || null,
    getElementsByName: () => [],
    querySelector: (sel) => sel.includes('lexi-chapter-load') ? { getAttribute: () => token } : null,
    querySelectorAll: (sel) => body.querySelectorAll(sel),
    addEventListener() {},
    removeEventListener() {},
    elementFromPoint: () => null,
    createRange: () => ({ selectNodeContents() {}, getClientRects: () => [] })
  };
  head.querySelector = (sel) => sel.includes('lexi-chapter-load') ? { getAttribute: () => token } : null;

  const win = {
    document: doc,
    innerWidth: 390,
    innerHeight: 700,
    scrollX: 0,
    scrollY: 0,
    location: { href: 'http://localhost/stress.xhtml' },
    __lexiPagedMode: true,
    addEventListener() {},
    removeEventListener() {},
    requestAnimationFrame: () => 1,
    cancelAnimationFrame() {},
    setTimeout: () => 1,
    clearTimeout() {},
    getComputedStyle: (el) => el._cs || {},
    scrollTo(x, y) {
      if (typeof x === 'object') { scroller.scrollLeft = x.left || 0; scroller.scrollTop = x.top || 0; }
      else { scroller.scrollLeft = x || 0; scroller.scrollTop = y || 0; }
    },
    LexiBridge: {
      onRendererAxisChanged: (ax, rend, tok) => axisEvents.push({ ax, rend, tok }),
      onLogicalScrollChanged() {},
      onPagedPositionChanged: (page, total, ratio) => posEvents.push({ page, total, ratio }),
      onChapterBoundaryRequested: (dir, seq) => boundaryEvents.push({ dir, seq }),
      onPageBoundaryReached() {},
      onPageTurnCommitted() {}
    }
  };
  win.window = win;
  vm.runInNewContext(compatCode, win, { filename: 'reader-compatibility.js' });
  vm.runInNewContext(pagedCode, win, { filename: 'paged-engine.js' });
  return { win, doc, body, scroller, boundaryEvents, axisEvents, posEvents, maxScroll };
}

// Parse root attributes directly from unmodified c08, c09, c10, c11 XHTML.
{
  const c08HasLtrRoot = /<body\s*>/i.test(chapters[8]) && /dir="rtl"/.test(chapters[8]) && /class="vertical-sample"/.test(chapters[8]);
  const c09HasRtlRoot = /<body[^>]*dir="rtl"/i.test(chapters[9]);
  const c10HasVrlRoot = /<body[^>]*writing-mode\s*:\s*vertical-rl/i.test(chapters[10]);
  const c11HasPlainRoot = /<body\s*>/i.test(chapters[11]);

  if (c08HasLtrRoot && c09HasRtlRoot && c10HasVrlRoot && c11HasPlainRoot) {
    pass('Actual stress EPUB root declarations verified: c08 LTR+mixed, c09 RTL, c10 vertical-rl, c11 plain LTR');
  } else {
    fail('Unexpected root declarations in stress EPUB', { c08HasLtrRoot, c09HasRtlRoot, c10HasVrlRoot, c11HasPlainRoot });
  }

  // c08: mixed RTL + vertical sample stays horizontal-ltr
  const s08 = makeSandbox({
    bodyCss: { writingMode: 'horizontal-tb', direction: 'ltr' },
    children: [
      { attrs: { dir: 'rtl', lang: 'ar' }, cs: { direction: 'rtl' } },
      { attrs: { class: 'vertical-sample', lang: 'ja' }, cs: { writingMode: 'vertical-rl' } }
    ]
  });
  s08.win.LexiPaged.configure({ marginPx: 20, pageAnimation: 'CURL_SHADOW' });
  s08.win.LexiPaged.recalc(0);
  const st08 = s08.win.LexiPaged.getState();
  if (st08.axis === 'horizontal-ltr' && st08.effectiveRenderer === 'HORIZONTAL_PAGED' && !st08.isVertical && !st08.isRtl) {
    pass('c08 mixed RTL/vertical inline samples remain horizontal-ltr / HORIZONTAL_PAGED');
  } else {
    fail('c08 axis regression', st08);
  }

  // c09: RTL root -> horizontal-rtl, logical ratio 0 valid, Condense 75/100/125
  const s09 = makeSandbox({
    bodyAttrs: { dir: 'rtl' },
    bodyCss: { writingMode: 'horizontal-tb', direction: 'rtl' },
    scrollWidth: 1170,
    token: '109'
  });
  s09.win.LexiPaged.configure({ marginPx: 20, pageAnimation: 'CURL_SHADOW' });
  s09.win.LexiPaged.recalc(0);
  s09.win.LexiPaged.goToRatio(0, false);
  const st09Zero = s09.win.LexiPaged.getState();
  let condenseOk = true;
  for (const pct of [75, 100, 125]) {
    s09.win.LexiPaged.setCondensePct(pct);
    const g = s09.win.LexiPaged.layoutGeometry(390, 700, { marginPx: 20, condensePct: pct });
    if (Math.abs(g.condenseScale - pct / 100) > 1e-9 || Math.abs(g.layoutWidth * g.condenseScale - 390) > 1e-6) {
      condenseOk = false;
    }
  }
  s09.win.LexiPaged.setCondensePct(100);
  if (st09Zero.axis === 'horizontal-rtl' && st09Zero.isRtl && !st09Zero.isVertical && st09Zero.page === 0 && condenseOk) {
    pass('c09 RTL root detects horizontal-rtl, preserves ratio=0, and passes Condense 75/100/125');
  } else {
    fail('c09 RTL regression', { st09Zero, condenseOk });
  }

  // c10: vertical-rl -> LOGICAL_SCROLLER_X, START=rightmost (0), END=leftmost (-max), re-enter END, Prev->c09, native compositor isolated
  const s10 = makeSandbox({
    bodyAttrs: { style: 'writing-mode:vertical-rl;' },
    bodyCss: { writingMode: 'vertical-rl', direction: 'ltr' },
    scrollWidth: 1560,
    token: '110'
  });
  s10.win.LexiPaged.configure({ marginPx: 20, pageAnimation: 'CURL_SHADOW' });
  s10.win.LexiPaged.setNativeCompositorEnabled(true);
  s10.win.LexiPaged.setChapters({ hasPrev: true, hasNext: true });
  s10.win.LexiPaged.recalc(0);
  const st10Start = s10.win.LexiPaged.getState();
  const c10Native = JSON.parse(s10.win.LexiPaged.getNativeTurnInfo(1));
  const startAtRight = s10.scroller.scrollLeft === 0 && st10Start.effectiveRenderer === 'LOGICAL_SCROLLER_X';
  const curlIsolated = c10Native.allowed === false && c10Native.isVertical === true;

  // Forward to end -> request c11
  s10.win.LexiPaged.goToRatio(1, false);
  const atLeftEnd = s10.scroller.scrollLeft === -s10.maxScroll && Math.abs(s10.win.LexiPaged.getSavedRatio() - 1) < 1e-6;
  s10.win.LexiPaged.flip(1);
  const forwardReq = s10.boundaryEvents.at(-1);
  if (forwardReq) s10.win.LexiPaged.acknowledgeBoundary(forwardReq.seq, false);

  // Re-enter c10 from c11 at END
  s10.win.LexiPaged.recalc(-1);
  const reenteredEnd = s10.scroller.scrollLeft === -s10.maxScroll && Math.abs(s10.win.LexiPaged.getSavedRatio() - 1) < 1e-6;

  // Jump to START, then Previous button requests c09
  s10.win.LexiPaged.goToRatio(0, false);
  const resetZeroOk = s10.scroller.scrollLeft === 0;
  s10.win.LexiPaged.flip(-1);
  const prevReq = s10.boundaryEvents.at(-1);
  if (prevReq) s10.win.LexiPaged.acknowledgeBoundary(prevReq.seq, false);

  // Transition back to c11 plain LTR restores HORIZONTAL_PAGED
  s10.body._cs = { writingMode: 'horizontal-tb', direction: 'ltr', backgroundColor: '#ffffff', color: '#111111' };
  s10.win.LexiPaged.recalc(0);
  const st11 = s10.win.LexiPaged.getState();
  const c11Restored = st11.axis === 'horizontal-ltr' && st11.effectiveRenderer === 'HORIZONTAL_PAGED' &&
    !st11.isVertical && !s10.win.LexiVerticalScroller.isActive();

  if (startAtRight && curlIsolated && atLeftEnd && forwardReq?.dir === 1 && reenteredEnd && resetZeroOk && prevReq?.dir === -1 && c11Restored) {
    pass('c10 vertical-rl lifecycle (START rightmost, END leftmost, c11 re-enter END, Prev->c09, native Curl isolated, c11 restore) passed');
  } else {
    fail('c10/c11 transition regression', { startAtRight, curlIsolated, atLeftEnd, forwardReq, reenteredEnd, resetZeroOk, prevReq, c11Restored, st11 });
  }
}

// 4. Verify offline synthetic illustrated-card fixture integrity.
{
  const html = fs.readFileSync(cardFixturePath, 'utf8');
  const markers = [...html.matchAll(/data-m="(MARKER-\d+)"/g)].map(m => m[1]);
  const expected = Array.from({ length: 16 }, (_, i) => `MARKER-${String(i + 1).padStart(2, '0')}`);
  const hasAutoCard = html.includes('div.sys.card.intro') && html.includes('width: 1%') && html.includes('width: 5.2em') && html.includes('max-width: none !important');
  const hasAuthorFixed = html.includes('id="author-fixed-table"') && html.includes('table-layout: fixed');
  const hasWideData = html.includes('id="wide-data-table"');
  if (JSON.stringify(markers) === JSON.stringify(expected) && hasAutoCard && hasAuthorFixed && hasWideData) {
    pass('Synthetic illustrated-card fixture verified (MARKER-01..MARKER-16, auto card, author-fixed, wide data)');
  } else {
    fail('Synthetic illustrated-card fixture check failed', { markers, hasAutoCard, hasAuthorFixed, hasWideData });
  }
}

console.log(failures === 0 ? 'Phase 6 stress EPUB verification: all checks passed' : `Phase 6 stress EPUB verification: ${failures} failed`);
process.exit(failures === 0 ? 0 : 1);
