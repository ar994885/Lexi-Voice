/**
 * reader-compatibility.js — Shared reversible reader compatibility layer (Phase 1: S1/S2/S3).
 *
 * Runs in both Continuous Flow (EpubWebView.kt) and Paged (PagedReader.kt) modes before
 * presentation and on theme/typography/viewport changes.
 *
 * Guarantees:
 * - Never modifies EPUB files, chapter text, sentence IDs, link hrefs, or semantic markup.
 * - Never targets fixture-specific selectors, filenames, or chapter titles.
 * - Every inline declaration edit records exact prior value + priority for full restoration.
 * - Bounded node budget; no per-frame measurement loops or DOM wrapper insertion.
 */
(function (global) {
  'use strict';

  if (global.LexiCompat && global.LexiCompat.installed) return;

  var STYLE_ID = 'lexi-compat-style';
  var LOCAL_SURFACE_ATTR = 'data-lexi-local-surface';
  var NUMBER_LINK_ATTR = 'data-lexi-number-link';
  var HSCROLL_ATTR = 'data-lexi-hscroll';
  var FRAGMENTABLE_ATTR = 'data-lexi-fragmentable';
  var OVERSIZED_ROW_ATTR = 'data-lexi-oversized-row';
  var DIR_ATTR = 'data-lexi-dir';
  var AXIS_ATTR = 'data-lexi-axis';
  var VERTICAL_STYLE_ID = 'lexi-vertical-style';
  var VERTICAL_OVERRIDE_ATTR = 'data-lexi-vertical-override';
  var HORIZONTAL_VERTICAL_STYLE_ID = 'lexi-horiz-for-vertical-style';
  var COMPAT_NODE_LIMIT = 400;
  var COMPAT_CONTAINER_LIMIT = 1000;
  var COMPAT_TOTAL_NODE_LIMIT = 8000;
  var COMPAT_CELL_LIMIT = 360;
  var MIN_CONTRAST_NORMAL = 4.5;
  var MIN_CONTRAST_LARGE = 3.0;
  var MIN_READABLE_CELL_PX = 36;
  var FRAGMENT_TALL_RATIO = 0.92;
  var MIN_ORPHAN_REMAINING_PX = 120;
  var MIN_ORPHAN_REMAINING_RATIO = 0.25;
  var FRAGMENTABLE_TAGS = { TABLE: 1, PRE: 1, BLOCKQUOTE: 1 };
  var INTENTIONAL_BREAK_RE = /^(?:page|column|always|left|right|recto|verso)$/i;
  var NUMERIC_CHIP_RE = /^[0-9]{1,6}$/;

  var NAMED_COLORS = {
    transparent: [0, 0, 0, 0],
    black: [0, 0, 0, 1],
    white: [255, 255, 255, 1],
    red: [255, 0, 0, 1],
    green: [0, 128, 0, 1],
    blue: [0, 0, 255, 1],
    yellow: [255, 255, 0, 1],
    cyan: [0, 255, 255, 1],
    aqua: [0, 255, 255, 1],
    magenta: [255, 0, 255, 1],
    fuchsia: [255, 0, 255, 1],
    gray: [128, 128, 128, 1],
    grey: [128, 128, 128, 1],
    silver: [192, 192, 192, 1],
    maroon: [128, 0, 0, 1],
    olive: [128, 128, 0, 1],
    lime: [0, 255, 0, 1],
    purple: [128, 0, 128, 1],
    teal: [0, 128, 128, 1],
    navy: [0, 0, 128, 1],
    orange: [255, 165, 0, 1]
  };

  var SKIP_TAGS = {
    SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEMPLATE: 1,
    IMG: 1, SVG: 1, VIDEO: 1, CANVAS: 1,
    IFRAME: 1, OBJECT: 1, EMBED: 1, PICTURE: 1, MATH: 1,
    BR: 1, HR: 1, WBR: 1, LINK: 1, META: 1
  };

  var HEADING_TAGS = { H1: 1, H2: 1, H3: 1, H4: 1, H5: 1, H6: 1 };
  var ROOT_STRUCT_TAGS = { HTML: 1, BODY: 1, MAIN: 1, ARTICLE: 1, SECTION: 1 };

  var state = {
    edits: {
      numeric: [],
      contrast: [],
      overflow: [],
      tocGutter: []
    },
    markedSurfaces: [],
    markedHScroll: [],
    markedFragmentable: [],
    markedOversizedRows: [],
    dirStampedBody: null,
    prevDirAttr: null,
    axisStampedHtml: null,
    prevHtmlAxisAttr: null,
    axisStampedBody: null,
    prevBodyAxisAttr: null,
    overrideStampedHtml: null,
    prevHtmlOverrideAttr: null,
    overrideStampedBody: null,
    prevBodyOverrideAttr: null,
    lastNaturalAxis: 'horizontal-ltr',
    lastEffectiveAxis: 'horizontal-ltr',
    lastHorizontalOverrideActive: false,
    lastIsFixedLayout: false,
    lastAxisInfoKey: null,
    vertical: {
      active: false,
      axis: 'horizontal-ltr',
      originMode: 'auto',
      scrollListener: null,
      resizeListener: null,
      positionFrame: null,
      settleTimer: null,
      lastPositionKey: null,
      lastPagedSampleAt: -Infinity,
      lastLogicalPos: 0,
      lastLogicalMax: 0,
      lastRatio: 0,
      lastPage: 0,
      lastTotal: 1,
      savedRatio: null,
      notifiedToken: null,
      marginTopPx: 14,
      marginBottomPx: 14,
      marginLeftPx: 20,
      marginRightPx: 20,
      isPagedHost: false
    },
    listenersInstalled: false,
    suppressTapUntil: 0,
    lastStats: {
      numericMarked: 0,
      numericFixed: 0,
      localSurfaces: 0,
      contrastFixed: 0,
      minWidthFixed: 0,
      tablesWrapped: 0,
      tablesScrolled: 0,
      preScrolled: 0,
      fragmentedBlocks: 0,
      oversizedRows: 0,
      unresolved: 0
    }
  };

  /* ====================================================================== */
  /* 1. PURE COLOR & CONTRAST HELPERS                                       */
  /* ====================================================================== */

  function clamp255(n) {
    return Math.max(0, Math.min(255, Math.round(n)));
  }

  function parseColor(raw) {
    if (!raw || typeof raw !== 'string') return null;
    var s = raw.trim().toLowerCase();
    if (!s || s === 'inherit' || s === 'initial' || s === 'unset' || s === 'currentcolor') return null;
    if (Object.prototype.hasOwnProperty.call(NAMED_COLORS, s)) {
      var nc = NAMED_COLORS[s];
      return { r: nc[0], g: nc[1], b: nc[2], a: nc[3] };
    }
    var hex = s.match(/^#([0-9a-f]{3,8})$/);
    if (hex) {
      var h = hex[1];
      if (h.length === 3 || h.length === 4) {
        return {
          r: parseInt(h[0] + h[0], 16),
          g: parseInt(h[1] + h[1], 16),
          b: parseInt(h[2] + h[2], 16),
          a: h.length === 4 ? parseInt(h[3] + h[3], 16) / 255 : 1
        };
      }
      if (h.length === 6 || h.length === 8) {
        return {
          r: parseInt(h.slice(0, 2), 16),
          g: parseInt(h.slice(2, 4), 16),
          b: parseInt(h.slice(4, 6), 16),
          a: h.length === 8 ? parseInt(h.slice(6, 8), 16) / 255 : 1
        };
      }
      return null;
    }
    var fn = s.match(/^rgba?\(\s*([^)]+)\s*\)$/);
    if (fn) {
      var body = fn[1].trim();
      var parts;
      var alpha = 1;
      if (body.indexOf('/') >= 0) {
        var slash = body.split('/');
        parts = slash[0].trim().split(/\s+/);
        alpha = parseAlpha(slash[1]);
      } else {
        parts = body.split(/[\s,]+/);
        if (parts.length >= 4) alpha = parseAlpha(parts[3]);
      }
      if (parts.length < 3) return null;
      var r = parseChannel(parts[0]);
      var g = parseChannel(parts[1]);
      var b = parseChannel(parts[2]);
      if (r === null || g === null || b === null || !isFinite(alpha)) return null;
      return { r: r, g: g, b: b, a: Math.max(0, Math.min(1, alpha)) };
    }
    var hsl = s.match(/^hsla?\(\s*([^)]+)\s*\)$/);
    if (hsl) {
      return parseHslBody(hsl[1].trim());
    }
    return null;
  }

  function parseHslBody(body) {
    var parts;
    var alpha = 1;
    if (body.indexOf('/') >= 0) {
      var slash = body.split('/');
      parts = slash[0].trim().split(/\s+/);
      alpha = parseAlpha(slash[1]);
    } else {
      parts = body.split(/[\s,]+/);
      if (parts.length >= 4) alpha = parseAlpha(parts[3]);
    }
    if (parts.length < 3 || !isFinite(alpha)) return null;
    var hRaw = parts[0].toLowerCase();
    var h = parseFloat(hRaw);
    if (!isFinite(h)) return null;
    if (hRaw.slice(-3) === 'rad') h = h * (180 / Math.PI);
    else if (hRaw.slice(-4) === 'grad') h = h * 0.9;
    else if (hRaw.slice(-4) === 'turn') h = h * 360;
    h = ((h % 360) + 360) % 360;
    var sat = parseFloat(parts[1]);
    var lit = parseFloat(parts[2]);
    if (!isFinite(sat) || !isFinite(lit)) return null;
    sat = Math.max(0, Math.min(100, sat)) / 100;
    lit = Math.max(0, Math.min(100, lit)) / 100;
    var c = (1 - Math.abs(2 * lit - 1)) * sat;
    var x = c * (1 - Math.abs(((h / 60) % 2) - 1));
    var m = lit - c / 2;
    var r1 = 0, g1 = 0, b1 = 0;
    if (h < 60) { r1 = c; g1 = x; }
    else if (h < 120) { r1 = x; g1 = c; }
    else if (h < 180) { g1 = c; b1 = x; }
    else if (h < 240) { g1 = x; b1 = c; }
    else if (h < 300) { r1 = x; b1 = c; }
    else { r1 = c; b1 = x; }
    return {
      r: clamp255((r1 + m) * 255),
      g: clamp255((g1 + m) * 255),
      b: clamp255((b1 + m) * 255),
      a: Math.max(0, Math.min(1, alpha))
    };
  }

  function extractGradientFunctionBodies(bgImage) {
    var bodies = [];
    if (!bgImage || typeof bgImage !== 'string') return bodies;
    var re = /(?:repeating-)?(?:linear|radial|conic)-gradient\s*\(/gi;
    var match;
    while ((match = re.exec(bgImage)) !== null) {
      var start = match.index + match[0].length;
      var depth = 1;
      var i = start;
      while (i < bgImage.length && depth > 0) {
        var ch = bgImage.charAt(i);
        if (ch === '(') depth++;
        else if (ch === ')') depth--;
        i++;
      }
      if (depth === 0) bodies.push(bgImage.slice(start, i - 1));
    }
    return bodies;
  }

  function parseGradientColor(bgImage, parentBg) {
    var bodies = extractGradientFunctionBodies(bgImage);
    if (!bodies.length) return null;
    var baseBg = parentBg || { r: 255, g: 255, b: 255, a: 1 };
    var sumR = 0, sumG = 0, sumB = 0, count = 0;
    var colorTokenRe = /rgba?\([^)]*\)|hsla?\([^)]*\)|#[0-9a-fA-F]{3,8}\b|\b(?:transparent|black|white|red|green|blue|yellow|cyan|aqua|magenta|fuchsia|gr[ae]y|silver|maroon|olive|lime|purple|teal|navy|orange)\b/gi;
    for (var b = 0; b < bodies.length; b++) {
      var tokens = bodies[b].match(colorTokenRe);
      if (!tokens) continue;
      for (var t = 0; t < tokens.length; t++) {
        var parsed = parseColor(tokens[t]);
        if (!parsed) continue;
        var comp = parsed.a < 1 ? compositeColor(parsed, baseBg) : parsed;
        sumR += comp.r;
        sumG += comp.g;
        sumB += comp.b;
        count++;
      }
    }
    if (!count) return null;
    return {
      r: clamp255(sumR / count),
      g: clamp255(sumG / count),
      b: clamp255(sumB / count),
      a: 1
    };
  }

  function parseChannel(token) {
    if (!token) return null;
    if (token.slice(-1) === '%') {
      var pct = parseFloat(token);
      return isFinite(pct) ? clamp255((pct / 100) * 255) : null;
    }
    var v = parseFloat(token);
    return isFinite(v) ? clamp255(v) : null;
  }

  function parseAlpha(token) {
    if (!token) return 1;
    var t = token.trim();
    if (t.slice(-1) === '%') return parseFloat(t) / 100;
    return parseFloat(t);
  }

  function compositeColor(fg, bg) {
    if (!fg) return bg || { r: 255, g: 255, b: 255, a: 1 };
    if (!bg) return { r: fg.r, g: fg.g, b: fg.b, a: fg.a };
    var a = fg.a;
    var inv = 1 - a;
    var outA = a + bg.a * inv;
    if (outA <= 0) return { r: 0, g: 0, b: 0, a: 0 };
    return {
      r: clamp255((fg.r * a + bg.r * bg.a * inv) / outA),
      g: clamp255((fg.g * a + bg.g * bg.a * inv) / outA),
      b: clamp255((fg.b * a + bg.b * bg.a * inv) / outA),
      a: outA
    };
  }

  function toLinear(channel) {
    var c = Math.max(0, Math.min(1, channel / 255));
    return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  }

  function relativeLuminance(rgb) {
    return 0.2126 * toLinear(rgb.r) + 0.7152 * toLinear(rgb.g) + 0.0722 * toLinear(rgb.b);
  }

  function contrastRatio(a, b) {
    var l1 = relativeLuminance(a);
    var l2 = relativeLuminance(b);
    var hi = Math.max(l1, l2);
    var lo = Math.min(l1, l2);
    return (hi + 0.05) / (lo + 0.05);
  }

  function colorDistance(a, b) {
    var dr = a.r - b.r;
    var dg = a.g - b.g;
    var db = a.b - b.b;
    return Math.sqrt(dr * dr + dg * dg + db * db);
  }

  function rgbToHex(rgb) {
    function part(n) {
      var s = clamp255(n).toString(16);
      return s.length === 1 ? '0' + s : s;
    }
    return '#' + part(rgb.r) + part(rgb.g) + part(rgb.b);
  }

  function pickReadableColor(bgRgb, preferredLight, preferredDark, minRatio) {
    var light = preferredLight || { r: 242, g: 242, b: 242, a: 1 };
    var dark = preferredDark || { r: 24, g: 28, b: 32, a: 1 };
    var threshold = minRatio || MIN_CONTRAST_NORMAL;
    var cLight = contrastRatio(light, bgRgb);
    var cDark = contrastRatio(dark, bgRgb);
    var best = cLight >= cDark ? light : dark;
    var bestRatio = Math.max(cLight, cDark);
    if (bestRatio >= threshold) return best;
    var pureWhite = { r: 255, g: 255, b: 255, a: 1 };
    var pureBlack = { r: 0, g: 0, b: 0, a: 1 };
    var cw = contrastRatio(pureWhite, bgRgb);
    var cb = contrastRatio(pureBlack, bgRgb);
    return cw >= cb ? pureWhite : pureBlack;
  }

  function pickReadableLinkColor(bgRgb) {
    var darkBgLink = { r: 140, g: 196, b: 255, a: 1 };   // #8CC4FF
    var lightBgLink = { r: 11, g: 79, b: 156, a: 1 };   // #0B4F9C
    var cd = contrastRatio(darkBgLink, bgRgb);
    var cl = contrastRatio(lightBgLink, bgRgb);
    var best = cd >= cl ? darkBgLink : lightBgLink;
    if (Math.max(cd, cl) >= MIN_CONTRAST_NORMAL) return best;
    return pickReadableColor(bgRgb, { r: 255, g: 255, b: 255, a: 1 }, { r: 0, g: 0, b: 0, a: 1 }, MIN_CONTRAST_NORMAL);
  }

  function isNumericChipText(text) {
    return NUMERIC_CHIP_RE.test(String(text || '').trim());
  }

  /* ====================================================================== */
  /* 2. REVERSIBLE INLINE STYLE LEDGER                                      */
  /* ====================================================================== */

  function setTrackedStyle(bucket, node, prop, value, priority) {
    if (!node || !node.style || typeof node.style.setProperty !== 'function') return;
    var prevVal = node.style.getPropertyValue ? node.style.getPropertyValue(prop) : '';
    var prevPrio = node.style.getPropertyPriority ? node.style.getPropertyPriority(prop) : '';
    bucket.push({
      node: node,
      prop: prop,
      prevVal: prevVal,
      prevPrio: prevPrio,
      appliedVal: value,
      appliedPrio: priority || ''
    });
    node.style.setProperty(prop, value, priority || '');
  }

  function restoreBucket(bucket) {
    for (var i = bucket.length - 1; i >= 0; i--) {
      var e = bucket[i];
      if (!e.node || !e.node.style) continue;
      // Only revert properties that still hold the exact declaration we wrote.
      var curVal = e.node.style.getPropertyValue ? e.node.style.getPropertyValue(e.prop) : '';
      var curPrio = e.node.style.getPropertyPriority ? e.node.style.getPropertyPriority(e.prop) : '';
      if (curVal !== e.appliedVal || curPrio !== e.appliedPrio) continue;
      if (e.prevVal) e.node.style.setProperty(e.prop, e.prevVal, e.prevPrio);
      else e.node.style.removeProperty(e.prop);
    }
    bucket.length = 0;
  }

  function restoreAttributes(nodes, attr) {
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n && n.hasAttribute && n.hasAttribute(attr)) n.removeAttribute(attr);
    }
    nodes.length = 0;
  }

  function ensureCompatStyle(doc) {
    if (!doc || !doc.createElement) return;
    var parent = doc.head || doc.documentElement;
    if (!parent) return;
    var el = doc.getElementById ? doc.getElementById(STYLE_ID) : null;
    if (!el) {
      el = doc.createElement('style');
      el.id = STYLE_ID;
    }
    var css =
      'html body a[' + NUMBER_LINK_ATTR + ']{' +
      'white-space:nowrap!important;overflow-wrap:normal!important;word-break:normal!important;' +
      '}';
    if (el.textContent !== css) el.textContent = css;
    if (el.parentNode !== parent || parent.lastChild !== el) parent.appendChild(el);
  }

  // In-book tables of contents are not ordinary prose. A publisher's more-specific
  // body.toc padding shorthand can set the physical sides to zero, even after the
  // Flow theme has installed body padding and normalized its margins.
  function hasTocToken(raw, token) {
    return String(raw || '').trim().split(/\s+/).indexOf(token) !== -1;
  }

  function isSemanticToc(node) {
    if (!node || !node.getAttribute) return false;
    var epubType = node.getAttribute('epub:type');
    if (!epubType && node.getAttributeNS) {
      epubType = node.getAttributeNS('http://www.idpf.org/2007/ops', 'type');
    }
    return hasTocToken(epubType, 'toc') ||
      hasTocToken(node.getAttribute('role'), 'doc-toc');
  }

  function isTocOrBodyTocRoot(node) {
    if (!node) return false;
    return isSemanticToc(node) ||
      !!(node.classList && node.classList.contains('toc') && node.querySelectorAll &&
         node.querySelectorAll('ol, ul').length && node.querySelectorAll('a[href]').length);
  }

  function isDenseNumericNav(nav) {
    if (!nav || !nav.tagName || String(nav.tagName).toUpperCase() !== 'NAV') return false;
    if (isSemanticToc(nav) || !nav.querySelectorAll) return false;
    var ancestor = nav.parentElement;
    while (ancestor) {
      if (isSemanticToc(ancestor)) return false;
      ancestor = ancestor.parentElement;
    }
    var links = nav.querySelectorAll('a[href]');
    if (links.length < 12) return false;
    var numericCount = 0;
    var numericChars = 0;
    for (var i = 0; i < links.length; i++) {
      var label = String(links[i].textContent || '').trim();
      if (isNumericChipText(label)) {
        numericCount++;
        numericChars += label.length;
      }
    }
    if (numericCount / links.length < 0.85) return false;
    var totalChars = String(nav.textContent || '').replace(/\s+/g, '').length;
    return totalChars > 0 && numericChars / totalChars >= 0.7;
  }

  function hasDenseNumericNav(root) {
    if (!root || !root.querySelectorAll) return false;
    var navs = root.querySelectorAll('nav');
    for (var i = 0; i < navs.length; i++) {
      if (isDenseNumericNav(navs[i])) return true;
    }
    return false;
  }

  function flowTocTargets(root) {
    // Match explicit EPUB semantics, the conventional body.toc with an actual
    // linked list, or a chapter containing a dense numeric navigation index
    // (<nav> dominated by numeric chip links). No title/filename inference.
    if (isTocOrBodyTocRoot(root) || hasDenseNumericNav(root)) {
      return [root];
    }
    if (!root.querySelectorAll) return [];
    var candidates = root.querySelectorAll('nav, [role~="doc-toc"], [epub\\:type]');
    var result = [];
    for (var i = 0; i < candidates.length; i++) {
      var node = candidates[i];
      if (!isSemanticToc(node)) continue;
      // An outer semantic TOC owns all nested lists, so never double-inset children.
      var ancestor = node.parentElement;
      var nested = false;
      while (ancestor && ancestor !== root) {
        if (isSemanticToc(ancestor)) { nested = true; break; }
        ancestor = ancestor.parentElement;
      }
      if (!nested) result.push(node);
    }
    return result;
  }

  // Top-level list geometry is often better evidence than the body box. Ordered
  // lists reserve indentation for outside markers, so a zero body padding is NOT
  // necessarily a zero visible gutter. Measure only representative outer entries
  // (never descendants of nested lists) and count their actual marker allowance.
  function effectiveTocListInsets(el, viewport) {
    if (!el.querySelectorAll) return null;
    var lists = el.querySelectorAll('ol, ul');
    var left = Infinity, right = Infinity, measured = false;
    var canvasContext = null;
    for (var i = 0, inspected = 0; i < lists.length && inspected < 8; i++) {
      var list = lists[i], ancestor = list.parentElement, nested = false;
      while (ancestor && ancestor !== el) {
        if (/^(OL|UL)$/.test(ancestor.tagName)) { nested = true; break; }
        ancestor = ancestor.parentElement;
      }
      if (nested || !list.children || !list.children.length) continue;
      inspected++;
      var count = list.children.length;
      var indices = [];
      for (var j = 0; j < Math.min(count, 8); j++) indices.push(j);
      if (count > 8) indices.push(count - 1);
      for (var k = 0; k < indices.length; k++) {
        var idx = indices[k], li = list.children[idx];
        if (!li || li.tagName !== 'LI' || !li.querySelector || !li.getBoundingClientRect) continue;
        var link = li.querySelector('a[href]');
        if (!link || !link.getBoundingClientRect) continue;
        var r = li.getBoundingClientRect(), lr = link.getBoundingClientRect();
        if (!(r.width > 0) || !(lr.width > 0)) continue;
        var cs = global.getComputedStyle(li);
        var l = Math.min(lr.left, r.left + parsePx(cs.paddingLeft) + parsePx(cs.borderLeftWidth));
        var rr = Math.max(lr.right, r.right - parsePx(cs.paddingRight) - parsePx(cs.borderRightWidth));
        var markerType = cs.listStyleType || 'none';
        var outside = cs.listStylePosition === 'outside' && markerType !== 'none';
        if (outside) {
          // Marker boxes are not directly exposed by DOM geometry. For the common
          // numeric/bullet styles estimate their visible width from the computed
          // marker font, including the separator. Unknown styles use a bounded
          // font-based reserve, not the full list's indentation.
          var size = Math.max(8, parsePx(cs.fontSize) || 16);
          var reserve = size * 1.25;
          var markerText = '';
          if (markerType === 'decimal' || markerType === 'decimal-leading-zero') {
            var startAttr = list.getAttribute('start'), valueAttr = li.getAttribute('value');
            var reversed = list.hasAttribute('reversed');
            var start = startAttr !== null ? Number(startAttr) : (reversed ? count : 1);
            var ordinal = valueAttr !== null ? Number(valueAttr) : start + (reversed ? -idx : idx);
            if (isFinite(ordinal)) markerText = String(ordinal).padStart(markerType === 'decimal-leading-zero' ? 2 : 1, '0') + '. ';
          } else if (/^(disc|circle|square)$/.test(markerType)) markerText = '• ';
          if (markerText) {
            try {
              if (!canvasContext) {
                var doc = el.ownerDocument;
                canvasContext = doc && doc.createElement('canvas').getContext('2d');
              }
              if (canvasContext) {
                var markerCs = global.getComputedStyle(li, '::marker');
                canvasContext.font = (markerCs && markerCs.font) || cs.font || size + 'px serif';
                reserve = Math.max(size * 0.5, canvasContext.measureText(markerText).width);
              }
            } catch (e) { /* use bounded reserve */ }
          }
          if (cs.direction === 'rtl') {
            rr = Math.max(lr.right, r.right + reserve);
            l = lr.left;
          } else {
            l = Math.min(lr.left, r.left - reserve);
            rr = lr.right;
          }
        }
        if (isFinite(l) && isFinite(rr)) {
          left = Math.min(left, l);
          right = Math.min(right, viewport - rr);
          measured = true;
        }
      }
    }
    return measured ? { left: left, right: right } : null;
  }

  function repairFlowTocGutter(root, cfg) {
    if (!global.getComputedStyle) return;
    var viewport = (root.ownerDocument && root.ownerDocument.documentElement &&
      root.ownerDocument.documentElement.clientWidth) || global.innerWidth || 0;
    if (!(viewport > 0)) return;
    // Sixteen CSS pixels is a conservative physical edge inset even when a user
    // has chosen a smaller ordinary reading margin. Retain larger custom values
    // as well as any already wider publisher padding.
    function desiredGutter(raw) {
      var value = typeof raw === 'number' && isFinite(raw) ? raw : 20;
      return Math.min(Math.max(16, Math.min(64, value)), viewport / 4);
    }
    var left = desiredGutter(cfg.flowTocMarginLeftPx);
    var right = desiredGutter(cfg.flowTocMarginRightPx);
    var targets = flowTocTargets(root);
    for (var i = 0; i < targets.length; i++) {
      var el = targets[i];
      var cs = global.getComputedStyle(el);
      var rect = el.getBoundingClientRect && el.getBoundingClientRect();
      if (!cs || normalizeWritingMode(cs.writingMode) !== 'horizontal-tb' || !rect || !(rect.width > 0) || !isFinite(rect.left) || !isFinite(rect.right)) continue;
      // The rect includes a publisher's actual outer inset and any ancestor padding.
      // Keep it, and supply only the missing physical side padding. No change to
      // margins, top/bottom padding, list indentation, or alignment.
      var padLeft = parsePx(cs.paddingLeft);
      var padRight = parsePx(cs.paddingRight);
      var isNumericIndexRoot = (el === root) && !isTocOrBodyTocRoot(el) && hasDenseNumericNav(el);
      var listInsets = isNumericIndexRoot ? null : effectiveTocListInsets(el, viewport);
      var gapLeft = listInsets ? listInsets.left : rect.left + padLeft + parsePx(cs.borderLeftWidth);
      var gapRight = listInsets ? listInsets.right : viewport - rect.right + padRight + parsePx(cs.borderRightWidth);
      if (isNumericIndexRoot && el.querySelectorAll) {
        var indexNavs = el.querySelectorAll('nav');
        for (var n = 0; n < indexNavs.length; n++) {
          if (!isDenseNumericNav(indexNavs[n]) || !indexNavs[n].getBoundingClientRect) continue;
          var nr = indexNavs[n].getBoundingClientRect();
          if (nr && nr.width > 0 && isFinite(nr.left) && isFinite(nr.right)) {
            gapLeft = Math.min(gapLeft, nr.left);
            gapRight = Math.min(gapRight, viewport - nr.right);
          }
        }
      }
      // Preserve a safe existing list inset; only add the missing distance.
      var needLeft = Math.ceil(padLeft + Math.max(0, Math.min(64, left - gapLeft)));
      var needRight = Math.ceil(padRight + Math.max(0, Math.min(64, right - gapRight)));
      var needsLeft = needLeft > padLeft + 0.5;
      var needsRight = needRight > padRight + 0.5;
      if (needsLeft) setTrackedStyle(state.edits.tocGutter, el, 'padding-left', needLeft + 'px', 'important');
      if (needsRight) setTrackedStyle(state.edits.tocGutter, el, 'padding-right', needRight + 'px', 'important');
      // An explicitly sized content-box (e.g. a 100%-wide semantic nav) may
      // grow when padding is added. Only switch box sizing if this repair
      // actually grew it, so the original width remains inside the page.
      if ((needsLeft || needsRight) && cs.boxSizing === 'content-box') {
        var after = el.getBoundingClientRect();
        if (after && after.width > rect.width + 1) {
          setTrackedStyle(state.edits.tocGutter, el, 'box-sizing', 'border-box', 'important');
        }
      }
    }
  }

  /* ====================================================================== */
  /* 3. S1 — NUMERIC LINK CHIP COMPATIBILITY                                */
  /* ====================================================================== */

  function markNumericLinks(root) {
    if (!root || !root.querySelectorAll) return 0;
    var links = root.querySelectorAll('a[href]');
    var marked = 0;
    for (var i = 0; i < links.length; i++) {
      var link = links[i];
      if (isNumericChipText(link.textContent)) {
        if (!link.hasAttribute(NUMBER_LINK_ATTR)) link.setAttribute(NUMBER_LINK_ATTR, '');
        marked++;
      } else if (link.hasAttribute(NUMBER_LINK_ATTR)) {
        link.removeAttribute(NUMBER_LINK_ATTR);
      }
    }
    return marked;
  }

  function parsePx(raw) {
    if (!raw || typeof raw !== 'string') return 0;
    var m = raw.trim().match(/^(-?\d+(?:\.\d+)?)px$/i);
    return m ? parseFloat(m[1]) : 0;
  }

  function innerContentWidth(el, cs) {
    var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
    if (!r || !isFinite(r.width)) return 0;
    var pad = parsePx(cs.paddingLeft) + parsePx(cs.paddingRight);
    var brd = parsePx(cs.borderLeftWidth) + parsePx(cs.borderRightWidth);
    return Math.max(0, r.width - pad - brd);
  }

  function numericChipNeedsExpansion(link, cs) {
    if (!link.getBoundingClientRect) return false;
    var boxW = innerContentWidth(link, cs);
    if (link.scrollWidth > 0 && link.clientWidth > 0 && link.scrollWidth > link.clientWidth + 1) {
      return true;
    }
    var doc = link.ownerDocument;
    if (doc && doc.createRange) {
      try {
        var range = doc.createRange();
        range.selectNodeContents(link);
        var rects = range.getClientRects ? range.getClientRects() : [];
        var visibleLines = 0;
        var textMaxW = 0;
        for (var i = 0; i < rects.length; i++) {
          var rc = rects[i];
          if (rc.width <= 0 || rc.height <= 0) continue;
          visibleLines++;
          if (rc.width > textMaxW) textMaxW = rc.width;
        }
        if (visibleLines > 1) return true;
        if (boxW > 0 && textMaxW > boxW + 1) return true;
      } catch (e) {}
    }
    return false;
  }

  function repairNumericLinks(root, measure) {
    restoreBucket(state.edits.numeric);
    var marked = markNumericLinks(root);
    state.lastStats.numericMarked = marked;
    state.lastStats.numericFixed = 0;
    if (!measure || !marked || !global.getComputedStyle || !root.querySelectorAll) return 0;

    var chips = root.querySelectorAll('a[' + NUMBER_LINK_ATTR + ']');
    var limit = Math.min(chips.length, COMPAT_NODE_LIMIT);
    var fixed = 0;
    for (var i = 0; i < limit; i++) {
      var chip = chips[i];
      var cs = global.getComputedStyle(chip);
      if (!cs) continue;
      if (!numericChipNeedsExpansion(chip, cs)) continue;
      var origRect = chip.getBoundingClientRect ? chip.getBoundingClientRect() : null;
      var prevMinPx = origRect && isFinite(origRect.width) && origRect.width > 0
        ? Math.round(origRect.width * 100) / 100
        : 0;
      var localEdits = [];
      setTrackedStyle(localEdits, chip, 'width', 'auto', 'important');
      if (prevMinPx > 0) {
        setTrackedStyle(localEdits, chip, 'min-width', prevMinPx + 'px', 'important');
      }
      var postCs = global.getComputedStyle(chip) || cs;
      if (numericChipNeedsExpansion(chip, postCs)) {
        // Still overflowing (e.g., unconstrained container narrower than digits); revert cleanly.
        restoreBucket(localEdits);
      } else {
        for (var k = 0; k < localEdits.length; k++) state.edits.numeric.push(localEdits[k]);
        fixed++;
      }
    }
    state.lastStats.numericFixed = fixed;
    return fixed;
  }

  /* ====================================================================== */
  /* 4. S2 — READABLE PUBLISHER FOREGROUND/BACKGROUND PAIRS                 */
  /* ====================================================================== */

  function isHighlightOrProtected(el) {
    if (!el || !el.classList) return false;
    if (el.classList.contains('lexi-active') || el.classList.contains('lexi-user-hl')) return true;
    if (el.id === 'lexi-turn-stage' || el.id === 'lexi-page-turn-shadow') return true;
    if (el.hasAttribute && el.hasAttribute('data-lexi-reader-aid')) return true;
    return false;
  }

  function hasDirectText(el) {
    var nodes = el.childNodes;
    if (!nodes) return false;
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (n.nodeType === 3 && n.nodeValue && /\S/.test(n.nodeValue)) return true;
    }
    return false;
  }

  function isLargeText(el, cs) {
    if (HEADING_TAGS[el.tagName]) return true;
    var px = parsePx(cs.fontSize);
    if (px >= 24) return true;
    var weight = parseInt(cs.fontWeight, 10);
    if (px >= 18.66 && (weight >= 700 || cs.fontWeight === 'bold')) return true;
    return false;
  }

  function repairContrast(root, cfg) {
    restoreBucket(state.edits.contrast);
    restoreAttributes(state.markedSurfaces, LOCAL_SURFACE_ATTR);
    state.lastStats.localSurfaces = 0;
    state.lastStats.contrastFixed = 0;

    if (!root || !cfg || !cfg.usePublisherStyling || !global.getComputedStyle) return;
    var rootBg = parseColor(cfg.bgHex) || (cfg.isDark ? { r: 18, g: 18, b: 18, a: 1 } : { r: 255, g: 255, b: 255, a: 1 });
    var rootText = parseColor(cfg.textHex) || (cfg.isDark ? { r: 230, g: 230, b: 230, a: 1 } : { r: 24, g: 24, b: 24, a: 1 });
    var lightFallback = cfg.isDark ? rootText : { r: 242, g: 242, b: 242, a: 1 };
    var darkFallback = cfg.isDark ? { r: 24, g: 28, b: 32, a: 1 } : rootText;
    var overrideAll = !!cfg.overridePublisherColors;

    var containersVisited = 0;
    var totalVisited = 0;
    var localSurfaces = 0;
    var contrastFixed = 0;

    function walk(el, parentBg, parentLocalFg, insideLocalSurface) {
      if (!el || el.nodeType !== 1 || totalVisited >= COMPAT_TOTAL_NODE_LIMIT) return;
      var tag = el.tagName;
      if (!tag || SKIP_TAGS[tag]) return;
      if (isHighlightOrProtected(el)) return;

      var isSentenceSpan = tag === 'SPAN' && el.classList && el.classList.contains('lexi-s');
      if (!isSentenceSpan && containersVisited >= COMPAT_CONTAINER_LIMIT) return;
      totalVisited++;

      var cs = global.getComputedStyle(el);
      if (!cs || cs.display === 'none') return;

      var rawBg = parseColor(cs.backgroundColor);
      var hasBgImage = !!(cs.backgroundImage && cs.backgroundImage !== 'none');
      var hasSolidBg = !!(rawBg && rawBg.a >= 0.12);
      var gradientBg = (!hasSolidBg && hasBgImage) ? parseGradientColor(cs.backgroundImage, parentBg) : null;
      var hasGradientBg = !!gradientBg;
      var effectiveBg = hasSolidBg
        ? compositeColor(rawBg, parentBg)
        : (hasGradientBg ? gradientBg : (rawBg && rawBg.a > 0 ? compositeColor(rawBg, parentBg) : parentBg));

      if (!isSentenceSpan || hasSolidBg || hasGradientBg) {
        containersVisited++;
      }

      var isDocRoot = tag === 'HTML' || tag === 'BODY';
      var isStructural = !!ROOT_STRUCT_TAGS[tag];
      var allowSurfaceBox = !isDocRoot && (hasGradientBg || !isStructural);
      var hasSurfacePaint = hasSolidBg || hasGradientBg;

      var bgDiffersFromRoot = hasSurfacePaint && allowSurfaceBox &&
        colorDistance(effectiveBg, rootBg) > 28;
      var bgDiffersFromParent = hasSurfacePaint && allowSurfaceBox &&
        colorDistance(effectiveBg, parentBg) > 28;

      var nextBg = effectiveBg;
      var nextLocalFg = parentLocalFg;
      var nextInsideSurface = insideLocalSurface;

      if (overrideAll && bgDiffersFromRoot) {
        if (contrastRatio(rootText, effectiveBg) < MIN_CONTRAST_NORMAL) {
          if (!hasBgImage) {
            // Solid publisher box under explicit Override Book Colors: clear box bg so
            // reader foreground/paper pair stays consistent everywhere.
            setTrackedStyle(state.edits.contrast, el, 'background-color', 'transparent', 'important');
            nextBg = parentBg;
            contrastFixed++;
          } else {
            // Image/gradient background kept intact; ensure legible foreground over it.
            var safeOverImg = pickReadableColor(effectiveBg, lightFallback, darkFallback, MIN_CONTRAST_NORMAL);
            el.setAttribute(LOCAL_SURFACE_ATTR, '1');
            state.markedSurfaces.push(el);
            localSurfaces++;
            setTrackedStyle(state.edits.contrast, el, 'color', rgbToHex(safeOverImg), 'important');
            nextLocalFg = safeOverImg;
            nextInsideSurface = true;
            contrastFixed++;
          }
        }
      } else if (!overrideAll && bgDiffersFromParent) {
        el.setAttribute(LOCAL_SURFACE_ATTR, '1');
        state.markedSurfaces.push(el);
        localSurfaces++;
        nextInsideSurface = true;
        var ownFg = parseColor(cs.color);
        var surfaceThreshold = isLargeText(el, cs) ? MIN_CONTRAST_LARGE : MIN_CONTRAST_NORMAL;
        if (ownFg && contrastRatio(ownFg, effectiveBg) >= surfaceThreshold) {
          nextLocalFg = ownFg;
        } else {
          var repairedSurfaceFg = pickReadableColor(effectiveBg, lightFallback, darkFallback, surfaceThreshold);
          setTrackedStyle(state.edits.contrast, el, 'color', rgbToHex(repairedSurfaceFg), 'important');
          nextLocalFg = repairedSurfaceFg;
          contrastFixed++;
        }
      }

      // Ensure links and text nodes inside a local surface (and unreadable non-panel prose
      // against the root theme) always meet readable contrast.
      var isLink = tag === 'A' && el.hasAttribute && el.hasAttribute('href');
      var checkText = isLink || hasDirectText(el);
      if (checkText) {
        var curFg = parseColor(cs.color);
        var minReq = isLargeText(el, cs) ? MIN_CONTRAST_LARGE : MIN_CONTRAST_NORMAL;
        if (nextInsideSurface) {
          if (!curFg || contrastRatio(curFg, nextBg) < minReq) {
            var targetRgb = isLink
              ? pickReadableLinkColor(nextBg)
              : (nextLocalFg && contrastRatio(nextLocalFg, nextBg) >= minReq
                  ? nextLocalFg
                  : pickReadableColor(nextBg, lightFallback, darkFallback, minReq));
            setTrackedStyle(state.edits.contrast, el, 'color', rgbToHex(targetRgb), 'important');
            contrastFixed++;
          }
        } else if (!overrideAll && !isLink && curFg && contrastRatio(curFg, rootBg) < 3.0) {
          // Only rescue genuinely low-contrast unboxed text on root paper; preserve intentional legible accents.
          setTrackedStyle(state.edits.contrast, el, 'color', rgbToHex(rootText), 'important');
          contrastFixed++;
        }
      }

      var children = el.children;
      if (!children) return;
      for (var i = 0; i < children.length && totalVisited < COMPAT_TOTAL_NODE_LIMIT; i++) {
        walk(children[i], nextBg, nextLocalFg, nextInsideSurface);
      }
    }

    var bodyChildren = root.children || [];
    for (var j = 0; j < bodyChildren.length && totalVisited < COMPAT_TOTAL_NODE_LIMIT; j++) {
      walk(bodyChildren[j], rootBg, null, false);
    }
    state.lastStats.localSurfaces = localSurfaces;
    state.lastStats.contrastFixed = contrastFixed;
  }

  /* ====================================================================== */
  /* 5. S3 — MEASURED HORIZONTAL OVERFLOW (FLOW + SHARED MIN-WIDTH)         */
  /* ====================================================================== */

  function elementInnerWidth(el) {
    if (!el || !global.getComputedStyle) return 0;
    var cs = global.getComputedStyle(el);
    if (!cs) return 0;
    var cw = el.clientWidth;
    if (!cw || cw <= 0) {
      var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      cw = r && isFinite(r.width) ? r.width : 0;
    }
    var pad = parsePx(cs.paddingLeft) + parsePx(cs.paddingRight);
    return Math.max(0, cw - pad);
  }

  function fragmentOverflows(node, maxWidth) {
    if (!node) return false;
    var r = node.getBoundingClientRect ? node.getBoundingClientRect() : null;
    if (r && r.width > maxWidth + 4 && r.height > 0) return true;
    if (node.clientWidth > 0 && node.scrollWidth > node.clientWidth + 4) return true;
    if (node.getClientRects) {
      var rects = node.getClientRects();
      for (var i = 0; i < rects.length; i++) {
        if (rects[i].right - rects[i].left > maxWidth + 4 && rects[i].bottom > rects[i].top) {
          return true;
        }
      }
    }
    return false;
  }

  function repairMeasuredMinWidths(root, maxWidth, editBucket) {
    if (!root || !root.querySelectorAll || !global.getComputedStyle || !isFinite(maxWidth) || maxWidth <= 0) {
      return { fixed: 0, unresolved: false };
    }
    var bucket = editBucket || state.edits.overflow;
    var nodes = root.querySelectorAll('div,section,article,aside,figure,table,pre,img,video,svg,p,blockquote,ul,ol');
    if (nodes.length > COMPAT_NODE_LIMIT) {
      nodes = root.querySelectorAll('[style*="min-width"]');
    }
    if (nodes.length > COMPAT_NODE_LIMIT) return { fixed: 0, unresolved: true };
    var fixed = 0;
    var unresolved = false;
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var cs = global.getComputedStyle(node);
      if (!cs || !/^\d+(?:\.\d+)?px$/.test(cs.minWidth || '')) continue;
      var minW = parseFloat(cs.minWidth);
      var parentAvail = node.parentElement ? elementInnerWidth(node.parentElement) : maxWidth;
      var targetW = parentAvail > 0 ? Math.min(parentAvail, maxWidth) : maxWidth;
      if (!isFinite(minW) || minW <= targetW + 4) continue;
      if (!fragmentOverflows(node, targetW)) continue;

      var local = [];
      setTrackedStyle(local, node, 'min-width', '0px', 'important');
      if (fragmentOverflows(node, targetW)) {
        restoreBucket(local);
        unresolved = true;
      } else {
        for (var k = 0; k < local.length; k++) bucket.push(local[k]);
        fixed++;
      }
    }
    return { fixed: fixed, unresolved: unresolved };
  }

  function tableCellsStayReadable(table) {
    var cells = table.querySelectorAll ? table.querySelectorAll('th, td') : [];
    var limit = Math.min(cells.length, 120);
    for (var i = 0; i < limit; i++) {
      var cell = cells[i];
      var txt = String(cell.textContent || '').trim();
      if (txt.length < 4) continue;
      var r = cell.getBoundingClientRect ? cell.getBoundingClientRect() : null;
      if (r && r.height > 0 && r.width > 0 && r.width < MIN_READABLE_CELL_PX) {
        return false;
      }
    }
    return true;
  }

  function markHorizontalScroller(el) {
    if (!el || !el.setAttribute) return;
    if (!el.hasAttribute(HSCROLL_ATTR)) {
      el.setAttribute(HSCROLL_ATTR, '1');
      state.markedHScroll.push(el);
    }
  }

  function repairFlowTables(root, availWidth) {
    var tables = root.querySelectorAll ? root.querySelectorAll('table') : [];
    var limit = Math.min(tables.length, 60);
    var wrapped = 0;
    var scrolled = 0;
    for (var i = 0; i < limit; i++) {
      var table = tables[i];
      var parentAvail = table.parentElement ? elementInnerWidth(table.parentElement) : availWidth;
      var targetW = parentAvail > 0 ? Math.min(parentAvail, availWidth) : availWidth;
      var r = table.getBoundingClientRect ? table.getBoundingClientRect() : null;
      var overflows = (r && r.width > targetW + 2) || (table.scrollWidth > targetW + 2);
      if (!overflows) continue;

      // Step 1: try safe wrapping on table cells first (keeps thead/tbody/caption/rowspan/colspan intact).
      var wrapEdits = [];
      setTrackedStyle(wrapEdits, table, 'max-width', '100%', 'important');
      setTrackedStyle(wrapEdits, table, 'width', '100%', 'important');
      var cells = table.querySelectorAll ? table.querySelectorAll('th, td') : [];
      var cellLimit = Math.min(cells.length, COMPAT_CELL_LIMIT);
      for (var c = 0; c < cellLimit; c++) {
        setTrackedStyle(wrapEdits, cells[c], 'overflow-wrap', 'anywhere', 'important');
        setTrackedStyle(wrapEdits, cells[c], 'word-break', 'break-word', 'important');
      }
      var postR = table.getBoundingClientRect ? table.getBoundingClientRect() : null;
      var fits = (!postR || postR.width <= targetW + 4) && table.scrollWidth <= targetW + 4;
      if (fits && tableCellsStayReadable(table)) {
        for (var w = 0; w < wrapEdits.length; w++) state.edits.overflow.push(wrapEdits[w]);
        wrapped++;
        continue;
      }

      // Step 2: revert ineffective/squeezing wrap and enable local horizontal scrolling directly on the table.
      restoreBucket(wrapEdits);
      setTrackedStyle(state.edits.overflow, table, 'display', 'block', 'important');
      setTrackedStyle(state.edits.overflow, table, 'overflow-x', 'auto', 'important');
      setTrackedStyle(state.edits.overflow, table, 'overflow-y', 'hidden', 'important');
      setTrackedStyle(state.edits.overflow, table, 'max-width', '100%', 'important');
      setTrackedStyle(state.edits.overflow, table, '-webkit-overflow-scrolling', 'touch', 'important');
      setTrackedStyle(state.edits.overflow, table, 'touch-action', 'pan-x pan-y', 'important');
      markHorizontalScroller(table);
      scrolled++;
    }
    state.lastStats.tablesWrapped = wrapped;
    state.lastStats.tablesScrolled = scrolled;
  }

  function repairFlowPreAndCode(root, availWidth) {
    var pres = root.querySelectorAll ? root.querySelectorAll('pre') : [];
    var preLimit = Math.min(pres.length, 100);
    var preScrolled = 0;
    for (var i = 0; i < preLimit; i++) {
      var pre = pres[i];
      var parentAvail = pre.parentElement ? elementInnerWidth(pre.parentElement) : availWidth;
      var targetW = parentAvail > 0 ? Math.min(parentAvail, availWidth) : availWidth;
      var r = pre.getBoundingClientRect ? pre.getBoundingClientRect() : null;
      var overflows = (pre.clientWidth > 0 && pre.scrollWidth > pre.clientWidth + 2) ||
        (r && r.width > targetW + 2);
      if (!overflows) continue;

      setTrackedStyle(state.edits.overflow, pre, 'overflow-x', 'auto', 'important');
      setTrackedStyle(state.edits.overflow, pre, 'max-width', '100%', 'important');
      setTrackedStyle(state.edits.overflow, pre, 'box-sizing', 'border-box', 'important');
      setTrackedStyle(state.edits.overflow, pre, '-webkit-overflow-scrolling', 'touch', 'important');
      setTrackedStyle(state.edits.overflow, pre, 'touch-action', 'pan-x pan-y', 'important');
      markHorizontalScroller(pre);
      preScrolled++;
    }
    // Inline code tokens outside <pre> wrap instead of clipping right edge.
    var codes = root.querySelectorAll ? root.querySelectorAll('code') : [];
    var codeLimit = Math.min(codes.length, 200);
    for (var j = 0; j < codeLimit; j++) {
      var code = codes[j];
      if (code.closest && code.closest('pre')) continue;
      var pAvail = code.parentElement ? elementInnerWidth(code.parentElement) : availWidth;
      var cr = code.getBoundingClientRect ? code.getBoundingClientRect() : null;
      if (cr && pAvail > 0 && cr.width > pAvail + 2) {
        setTrackedStyle(state.edits.overflow, code, 'overflow-wrap', 'anywhere', 'important');
        setTrackedStyle(state.edits.overflow, code, 'word-break', 'break-word', 'important');
      }
    }
    state.lastStats.preScrolled = preScrolled;
  }

  function repairFlowOverflow(root) {
    restoreBucket(state.edits.overflow);
    restoreAttributes(state.markedHScroll, HSCROLL_ATTR);
    state.lastStats.minWidthFixed = 0;
    state.lastStats.tablesWrapped = 0;
    state.lastStats.tablesScrolled = 0;
    state.lastStats.preScrolled = 0;
    state.lastStats.unresolved = 0;
    if (!root || !global.getComputedStyle) return;

    var vpW = (global.document && global.document.documentElement && global.document.documentElement.clientWidth) ||
      global.innerWidth || 0;
    var bodyAvail = elementInnerWidth(root);
    var avail = bodyAvail > 0 && vpW > 0 ? Math.min(bodyAvail, vpW) : (bodyAvail || vpW);
    if (!isFinite(avail) || avail <= 0) return;

    var mw = repairMeasuredMinWidths(root, avail, state.edits.overflow);
    state.lastStats.minWidthFixed = mw.fixed;
    if (mw.unresolved) state.lastStats.unresolved += 1;

    repairFlowTables(root, avail);
    repairFlowPreAndCode(root, avail);
  }

  /* ====================================================================== */
  /* 6. NESTED HORIZONTAL SCROLL GESTURE GUARD                              */
  /* ====================================================================== */

  function installScrollGestureGuard() {
    if (state.listenersInstalled || !global.document || !global.document.addEventListener) return;
    state.listenersInstalled = true;
    var startX = 0;
    var startY = 0;
    var tracking = false;
    var dragged = false;

    global.document.addEventListener('touchstart', function (ev) {
      var target = ev.target;
      var scroller = target && target.closest ? target.closest('[' + HSCROLL_ATTR + ']') : null;
      if (!scroller || !ev.touches || !ev.touches.length) {
        tracking = false;
        dragged = false;
        return;
      }
      tracking = true;
      dragged = false;
      startX = ev.touches[0].clientX;
      startY = ev.touches[0].clientY;
    }, { passive: true, capture: true });

    global.document.addEventListener('touchmove', function (ev) {
      if (!tracking || !ev.touches || !ev.touches.length) return;
      var dx = ev.touches[0].clientX - startX;
      var dy = ev.touches[0].clientY - startY;
      if (!dragged && Math.abs(dx) > 8 && Math.abs(dx) >= Math.abs(dy)) {
        dragged = true;
        state.suppressTapUntil = Date.now() + 350;
      } else if (dragged) {
        state.suppressTapUntil = Date.now() + 350;
      }
    }, { passive: true, capture: true });

    global.document.addEventListener('touchend', function () {
      if (dragged) state.suppressTapUntil = Date.now() + 350;
      tracking = false;
      dragged = false;
    }, { passive: true, capture: true });

    global.document.addEventListener('click', function (ev) {
      if (Date.now() < state.suppressTapUntil) {
        if (ev.stopPropagation) ev.stopPropagation();
        if (ev.preventDefault) ev.preventDefault();
      }
    }, true);
  }

  function isPointInHorizontalScroller(clientX, clientY) {
    if (!global.document || !global.document.elementFromPoint) return false;
    var el = global.document.elementFromPoint(clientX, clientY);
    return !!(el && el.closest && el.closest('[' + HSCROLL_ATTR + ']'));
  }

  /* ====================================================================== */
  /* 6B. S4 — MEASURED PAGED FRAGMENTATION FOR TALL BLOCKS & ORPHAN HEADS   */
  /* ====================================================================== */

  function shouldFragmentBlock(info) {
    if (!info || !FRAGMENTABLE_TAGS[info.tag]) return { fragment: false, reason: 'non-fragmentable' };
    if (info.hasAuthorBreakBefore) return { fragment: false, reason: 'author-break' };
    var availH = info.availH;
    var blockH = info.blockHeight;
    if (!isFinite(availH) || availH <= 0 || !isFinite(blockH) || blockH <= 0) {
      return { fragment: false, reason: 'unmeasured' };
    }
    if (blockH > availH * FRAGMENT_TALL_RATIO) {
      return { fragment: true, reason: 'exceeds-column' };
    }
    if (info.afterHeading && info.headingInEarlierCol) {
      var minUseful = Math.min(availH * 0.65, Math.max(MIN_ORPHAN_REMAINING_PX, availH * MIN_ORPHAN_REMAINING_RATIO));
      if (isFinite(info.remainingInHeadingCol) && info.remainingInHeadingCol >= minUseful) {
        return { fragment: true, reason: 'orphan-heading' };
      }
    }
    return { fragment: false, reason: 'fits-keep-together' };
  }

  function previousContentSibling(el) {
    var prev = el ? el.previousElementSibling : null;
    while (prev) {
      var tag = prev.tagName;
      if (tag && !SKIP_TAGS[tag]) {
        var txt = String(prev.textContent || '').trim();
        if (txt.length > 0) return prev;
      }
      prev = prev.previousElementSibling;
    }
    return null;
  }

  function measureBlockFlowHeight(el) {
    if (!el) return 0;
    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
    var h = rect && isFinite(rect.height) ? rect.height : 0;
    if (el.getClientRects) {
      try {
        var rects = el.getClientRects();
        if (rects && rects.length > 1 && rects.length <= 64) {
          // Group column fragments by horizontal band so nested inline boxes aren't double-counted.
          var bands = [];
          for (var i = 0; i < rects.length; i++) {
            var r = rects[i];
            if (!r || r.height <= 0 || r.width <= 0) continue;
            var found = false;
            for (var b = 0; b < bands.length; b++) {
              if (Math.abs(bands[b].left - r.left) < 4) {
                bands[b].top = Math.min(bands[b].top, r.top);
                bands[b].bottom = Math.max(bands[b].bottom, r.bottom);
                found = true;
                break;
              }
            }
            if (!found) bands.push({ left: r.left, top: r.top, bottom: r.bottom });
          }
          var summed = 0;
          for (var k = 0; k < bands.length; k++) summed += Math.max(0, bands[k].bottom - bands[k].top);
          if (summed > h) h = summed;
        }
      } catch (e) {}
    }
    return h;
  }

  function hasAuthorBreakBefore(el) {
    if (!el || !global.getComputedStyle) return false;
    var cs = global.getComputedStyle(el);
    if (!cs) return false;
    var bb = cs.breakBefore || cs.webkitColumnBreakBefore || cs.pageBreakBefore || '';
    return INTENTIONAL_BREAK_RE.test(String(bb).trim());
  }

  function columnIndexForRect(rect, currentPage, pageW, colStep) {
    if (!rect || !isFinite(rect.left) || !isFinite(colStep) || colStep <= 0) return -1;
    var unshiftedLeft = rect.left + (currentPage || 0) * (pageW || colStep);
    return Math.floor((unshiftedLeft + 4) / colStep);
  }

  function restorePagedFragmentation() {
    var prevCount = state.markedFragmentable.length + state.markedOversizedRows.length;
    restoreAttributes(state.markedFragmentable, FRAGMENTABLE_ATTR);
    restoreAttributes(state.markedOversizedRows, OVERSIZED_ROW_ATTR);
    state.lastStats.fragmentedBlocks = 0;
    state.lastStats.oversizedRows = 0;
    return prevCount;
  }

  function repairPagedFragmentation(root, ctx) {
    var hadPrev = state.markedFragmentable.length > 0 || state.markedOversizedRows.length > 0;
    restorePagedFragmentation();
    if (!root || !root.querySelectorAll || !global.getComputedStyle) {
      return { fragmented: 0, oversizedRows: 0, changed: hadPrev, reasons: [] };
    }
    var availH = (ctx && isFinite(ctx.availH) && ctx.availH > 0)
      ? ctx.availH
      : (root.clientHeight || 0);
    var pageW = (ctx && isFinite(ctx.pageW) && ctx.pageW > 0) ? ctx.pageW : (global.innerWidth || 0);
    var colStep = (ctx && isFinite(ctx.colStep) && ctx.colStep > 0) ? ctx.colStep : pageW;
    var currentPage = (ctx && isFinite(ctx.currentPage)) ? ctx.currentPage : 0;
    if (!isFinite(availH) || availH <= 0) {
      return { fragmented: 0, oversizedRows: 0, changed: hadPrev, reasons: [] };
    }

    var bodyRect = root.getBoundingClientRect ? root.getBoundingClientRect() : null;
    var bodyTop = bodyRect && isFinite(bodyRect.top) ? bodyRect.top : 0;
    var candidates = root.querySelectorAll('table, pre, blockquote');
    var limit = Math.min(candidates.length, 80);
    var fragmented = 0;
    var oversizedRows = 0;
    var reasons = [];

    for (var i = 0; i < limit; i++) {
      var el = candidates[i];
      // Do not independently fragment nested tables/pres inside an already fragmented ancestor.
      if (el.parentElement && el.parentElement.closest && el.parentElement.closest('[' + FRAGMENTABLE_ATTR + ']')) {
        continue;
      }
      var cs = global.getComputedStyle(el);
      if (!cs || cs.display === 'none') continue;
      var blockH = measureBlockFlowHeight(el);
      var elRect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
      var prev = previousContentSibling(el);
      var afterHeading = !!(prev && HEADING_TAGS[prev.tagName]);
      var headingInEarlierCol = false;
      var remainingInHeadingCol = 0;
      if (afterHeading && elRect && prev.getBoundingClientRect) {
        var hRect = prev.getBoundingClientRect();
        var hCol = columnIndexForRect(hRect, currentPage, pageW, colStep);
        var eCol = columnIndexForRect(elRect, currentPage, pageW, colStep);
        if (hCol >= 0 && eCol >= 0 && eCol > hCol) {
          headingInEarlierCol = true;
          remainingInHeadingCol = Math.max(0, availH - (hRect.bottom - bodyTop));
        }
      }
      var decision = shouldFragmentBlock({
        tag: el.tagName,
        blockHeight: blockH,
        availH: availH,
        hasAuthorBreakBefore: hasAuthorBreakBefore(el),
        afterHeading: afterHeading,
        headingInEarlierCol: headingInEarlierCol,
        remainingInHeadingCol: remainingInHeadingCol
      });
      if (!decision.fragment) continue;

      el.setAttribute(FRAGMENTABLE_ATTR, '1');
      state.markedFragmentable.push(el);
      fragmented++;
      if (reasons.indexOf(decision.reason) === -1) reasons.push(decision.reason);

      if (el.tagName === 'TABLE' && el.querySelectorAll) {
        var rows = el.querySelectorAll('tr');
        var rowLimit = Math.min(rows.length, COMPAT_CELL_LIMIT);
        for (var r = 0; r < rowLimit; r++) {
          var row = rows[r];
          var rr = row.getBoundingClientRect ? row.getBoundingClientRect() : null;
          var rh = rr && isFinite(rr.height) ? rr.height : 0;
          if (rh > availH * FRAGMENT_TALL_RATIO) {
            row.setAttribute(OVERSIZED_ROW_ATTR, '1');
            state.markedOversizedRows.push(row);
            oversizedRows++;
          }
        }
      }
    }

    state.lastStats.fragmentedBlocks = fragmented;
    state.lastStats.oversizedRows = oversizedRows;
    return {
      fragmented: fragmented,
      oversizedRows: oversizedRows,
      changed: hadPrev || fragmented > 0,
      reasons: reasons
    };
  }

  /* ====================================================================== */
  /* 6C. PHASE 3A — AXIS CLASSIFIER & NAMED-SPACE COORDINATE MAPPING        */
  /* ====================================================================== */

  function normalizeWritingMode(raw) {
    var wm = String(raw || 'horizontal-tb').trim().toLowerCase();
    if (wm === 'vertical-rl' || wm === 'sideways-rl') return 'vertical-rl';
    if (wm === 'vertical-lr' || wm === 'sideways-lr') return 'vertical-lr';
    return 'horizontal-tb';
  }

  function normalizeDirection(raw) {
    return String(raw || 'ltr').trim().toLowerCase() === 'rtl' ? 'rtl' : 'ltr';
  }

  /**
   * Computes the root document axis from computed styles on BOTH <html> and <body>
   * (body wins over html when overriding). Inline vertical/RTL children inside an
   * LTR body (e.g. mixed-script chapters) keep the chapter classified horizontal-ltr.
   */
  function detectDocumentAxis(doc) {
    var d = doc || global.document;
    var html = d && d.documentElement;
    var body = d && d.body;
    var gcs = global.getComputedStyle;
    var htmlCs = (html && gcs) ? gcs(html) : null;
    var bodyCs = (body && gcs) ? gcs(body) : null;

    var htmlWm = htmlCs && htmlCs.writingMode ? htmlCs.writingMode : (html && html.getAttribute ? (html.getAttribute('data-writing-mode') || '') : '');
    var bodyWm = bodyCs && bodyCs.writingMode ? bodyCs.writingMode : '';
    var writingMode = normalizeWritingMode(bodyWm || htmlWm || 'horizontal-tb');

    var htmlDir = htmlCs && htmlCs.direction ? htmlCs.direction : (html && html.getAttribute ? html.getAttribute('dir') : '');
    var bodyDir = bodyCs && bodyCs.direction ? bodyCs.direction : (body && body.getAttribute ? body.getAttribute('dir') : '');
    var direction = normalizeDirection(bodyDir || htmlDir || 'ltr');

    var axis;
    if (writingMode === 'vertical-rl') axis = 'vertical-rl';
    else if (writingMode === 'vertical-lr') axis = 'vertical-lr';
    else axis = direction === 'rtl' ? 'horizontal-rtl' : 'horizontal-ltr';

    return {
      axis: axis,
      writingMode: writingMode,
      direction: direction,
      isRtl: direction === 'rtl',
      isVertical: writingMode !== 'horizontal-tb'
    };
  }

  function restoreDirAttribute() {
    var body = state.dirStampedBody;
    if (!body) return;
    if (state.prevDirAttr === null) {
      if (body.removeAttribute) body.removeAttribute(DIR_ATTR);
    } else if (body.setAttribute) {
      body.setAttribute(DIR_ATTR, state.prevDirAttr);
    }
    state.dirStampedBody = null;
    state.prevDirAttr = null;
  }

  function syncBodyDirAttribute(doc, axisInfo) {
    restoreDirAttribute();
    var body = doc && doc.body;
    if (!body || !axisInfo || !axisInfo.isRtl) return;
    state.dirStampedBody = body;
    state.prevDirAttr = body.hasAttribute && body.hasAttribute(DIR_ATTR) ? body.getAttribute(DIR_ATTR) : null;
    if (body.setAttribute) body.setAttribute(DIR_ATTR, 'rtl');
  }

  /**
   * Computes single-source-of-truth horizontal strip metrics in content space
   * (untransformed layout where body width = W / s and column stride = W / s).
   *
   * Transform relation (transform-origin: 0 0):
   *   screen = s * content - T,   where T = pageTranslateX(strip, pageIdx)
   *   content = (screen + T) / s
   *
   * Span strictly reuses measureTotal's container geometry (Math.max(scrollWidth, W / s))
   * rather than glyph extremes, so trailing whitespace, collapsed margins and partially
   * filled last columns are never undercounted.
   */
  function computeHorizontalStripMetrics(params) {
    var W = Math.max(1, params && isFinite(params.pageW) ? params.pageW : 1);
    var s = (params && isFinite(params.condenseScale) && params.condenseScale > 0) ? params.condenseScale : 1;
    var contentStride = W / s;
    var bodySw = (params && isFinite(params.bodyScrollWidth) && params.bodyScrollWidth > 0) ? params.bodyScrollWidth : 0;
    var contentSpan = Math.max(bodySw, contentStride);
    var screenSpan = contentSpan * s;
    var total = Math.max(1, Math.ceil((screenSpan - 2) / W));
    var boxLeft = (params && isFinite(params.boxLeft)) ? params.boxLeft : 0;
    var isRtl = !!(params && params.isRtl);
    var contentMinLeft = (params && isFinite(params.contentMinLeft)) ? params.contentMinLeft : null;
    var negativeOverflow = isRtl && contentMinLeft !== null && contentMinLeft < boxLeft - 2;
    var originX = !isRtl
      ? boxLeft
      : (negativeOverflow ? boxLeft : boxLeft + contentSpan - contentStride);
    return {
      isRtl: isRtl,
      pageW: W,
      condenseScale: s,
      contentStride: contentStride,
      contentSpan: contentSpan,
      screenSpan: screenSpan,
      total: total,
      originX: originX,
      stepSign: isRtl ? -1 : 1,
      negativeOverflow: negativeOverflow
    };
  }

  /** Left edge of logical page `logicalPage` in content space. */
  function pageContentOrigin(strip, logicalPage) {
    return strip.originX + strip.stepSign * logicalPage * strip.contentStride;
  }

  /** Screen-space translation magnitude T so resting transform is translate3d(-T, 0, 0) [scaleX(s)]. */
  function pageTranslateX(strip, logicalPage) {
    return Math.round(pageContentOrigin(strip, logicalPage) * strip.condenseScale);
  }

  function screenToContentX(screenX, translateX, condenseScale) {
    var s = (isFinite(condenseScale) && condenseScale > 0) ? condenseScale : 1;
    return (screenX + translateX) / s;
  }

  /**
   * Maps a screen-space rect (including zero-width collapsed caret rects) back to
   * logical page index 0..total-1.
   *   LTR: floor(((rect.left + T) / s - originX + tol) / contentStride)
   *   RTL: floor(((originX + contentStride) - (rect.right + T) / s + tol) / contentStride)
   */
  function logicalPageForRect(rect, translateX, strip) {
    if (!rect || !strip) return 0;
    var s = strip.condenseScale;
    var stride = Math.max(1e-6, strip.contentStride);
    var tol = 4 / s;
    var raw;
    if (!strip.isRtl) {
      var contentLeft = (rect.left + translateX) / s;
      raw = Math.floor((contentLeft - strip.originX + tol) / stride);
    } else {
      var contentRight = (rect.right + translateX) / s;
      raw = Math.floor(((strip.originX + stride) - contentRight + tol) / stride);
    }
    return Math.max(0, Math.min(strip.total - 1, raw));
  }

  /**
   * Converts a screen-space rect into a logical screen-px band [left, right]
   * aligned with [logicalPage * pageW, (logicalPage + 1) * pageW].
   */
  function logicalBandForRect(rect, translateX, strip) {
    if (!rect || !strip) return null;
    var s = strip.condenseScale;
    var contentLeft = (rect.left + translateX) / s;
    var contentRight = (rect.right + translateX) / s;
    if (!strip.isRtl) {
      return {
        left: (contentLeft - strip.originX) * s,
        right: (contentRight - strip.originX) * s
      };
    }
    var logicalStartContent = strip.originX + strip.contentStride;
    return {
      left: (logicalStartContent - contentRight) * s,
      right: (logicalStartContent - contentLeft) * s
    };
  }

  /** Directional swipe commit rule: LTR swipes left for next; RTL swipes right for next. */
  function shouldCommitDirectionalTurn(progress, velocityPxPerMs, direction, isRtl) {
    var directionalVelocity = isRtl
      ? (direction === 'next' ? velocityPxPerMs : -velocityPxPerMs)
      : (direction === 'next' ? -velocityPxPerMs : velocityPxPerMs);
    if (directionalVelocity >= 0.35) return true;
    if (directionalVelocity <= -0.35) return false;
    return progress >= 0.3;
  }

  /* ====================================================================== */
  /* 6D. PHASE 3B/3C — LOGICAL_SCROLLER_X FOR VERTICAL-RL / VERTICAL-LR     */
  /* ====================================================================== */

  function clampNum(val, min, max) {
    if (!isFinite(val)) return min;
    return Math.min(max, Math.max(min, val));
  }

  function docToken() {
    try {
      var d = global.document;
      var marker = d && d.head && d.head.querySelector('meta[name="lexi-chapter-load"]');
      return marker ? (marker.getAttribute('content') || '') : '';
    } catch (e) { return ''; }
  }

  /**
   * Computes normalized logical horizontal scroll metrics for vertical-rl / vertical-lr.
   * Does NOT blindly assume Math.abs(scrollLeft): honours measured originMode:
   *   - 'positive-ltr' (vertical-lr, or legacy positive LTR): scrollLeft in [0, +maxScroll]
   *   - 'negative'     (Chromium/Blink vertical-rl):           scrollLeft in [-maxScroll, 0]
   *   - 'positive-rtl' (legacy positive RTL vertical-rl):      scrollLeft in [maxScroll, 0]
   */
  function computeLogicalScrollMetrics(params) {
    var axis = (params && params.axis) ? String(params.axis) : 'vertical-rl';
    var isRl = axis === 'vertical-rl';
    var clientW = Math.max(1, (params && isFinite(params.clientWidth) && params.clientWidth > 0) ? params.clientWidth : 1);
    var scrollW = (params && isFinite(params.scrollWidth) && params.scrollWidth > 0) ? params.scrollWidth : clientW;
    var rawScrollLeft = (params && isFinite(params.scrollLeft)) ? params.scrollLeft : 0;
    var maxScroll = Math.max(0, scrollW - clientW);
    var requestedOrigin = params && params.originMode ? String(params.originMode) : 'auto';
    var originMode;
    if (!isRl) {
      originMode = 'positive-ltr';
    } else if (requestedOrigin === 'negative' || requestedOrigin === 'positive-rtl' || requestedOrigin === 'positive-ltr') {
      originMode = requestedOrigin;
    } else if (rawScrollLeft < -0.5) {
      originMode = 'negative';
    } else {
      // Modern Blink/WebKit Android WebView default for vertical-rl is negative scrollLeft.
      originMode = 'negative';
    }

    var logicalPos;
    if (maxScroll <= 0) {
      logicalPos = 0;
    } else if (originMode === 'negative') {
      logicalPos = clampNum(-rawScrollLeft, 0, maxScroll);
    } else if (originMode === 'positive-rtl') {
      logicalPos = clampNum(maxScroll - rawScrollLeft, 0, maxScroll);
    } else {
      logicalPos = clampNum(rawScrollLeft, 0, maxScroll);
    }

    var ratio = maxScroll <= 0 ? 0 : clampNum(logicalPos / maxScroll, 0, 1);
    var total = Math.max(1, Math.ceil((Math.max(scrollW, clientW) - 2) / clientW));
    var page;
    if (total <= 1 || maxScroll <= 0) {
      page = 0;
    } else if (logicalPos >= maxScroll - 2) {
      page = total - 1;
    } else {
      page = clampNum(Math.floor((logicalPos + 2) / clientW), 0, total - 1);
    }

    return {
      axis: axis,
      isRtlBlockProgression: isRl,
      originMode: originMode,
      clientWidth: clientW,
      scrollWidth: scrollW,
      scrollLeft: rawScrollLeft,
      logicalMax: maxScroll,
      logicalPos: logicalPos,
      ratio: ratio,
      page: page,
      total: total
    };
  }

  function logicalToPhysicalScrollLeft(metrics, logicalPos) {
    if (!metrics) return 0;
    var maxScroll = Math.max(0, metrics.logicalMax || 0);
    var pos = clampNum(logicalPos, 0, maxScroll);
    if (metrics.originMode === 'negative') {
      return pos === 0 ? 0 : -pos;
    }
    if (metrics.originMode === 'positive-rtl') {
      return maxScroll - pos;
    }
    return pos;
  }

  function remainingLogicalDistance(metrics, direction) {
    if (!metrics) return 0;
    var maxScroll = Math.max(0, metrics.logicalMax || 0);
    var pos = clampNum(metrics.logicalPos || 0, 0, maxScroll);
    return direction === 'prev' ? pos : Math.max(0, maxScroll - pos);
  }

  function logicalStepTarget(metrics, direction, overlapPx) {
    if (!metrics) return { targetLogical: 0, targetScrollLeft: 0, moved: false, atBoundary: true };
    var maxScroll = Math.max(0, metrics.logicalMax || 0);
    var pos = clampNum(metrics.logicalPos || 0, 0, maxScroll);
    var dir = direction < 0 || direction === 'prev' ? -1 : 1;
    var remaining = remainingLogicalDistance(metrics, dir < 0 ? 'prev' : 'next');
    if (maxScroll <= 2 || remaining <= 2) {
      return {
        targetLogical: dir < 0 ? 0 : maxScroll,
        targetScrollLeft: logicalToPhysicalScrollLeft(metrics, dir < 0 ? 0 : maxScroll),
        moved: false,
        atBoundary: true,
        boundaryDir: dir
      };
    }
    var clientW = Math.max(1, metrics.clientWidth || 1);
    var safeOverlap = isFinite(overlapPx) ? clampNum(overlapPx, 0, clientW * 0.35) : Math.round(clientW * 0.12);
    var step = Math.max(1, Math.round(Math.max(clientW * 0.5, clientW - safeOverlap)));
    var target = clampNum(pos + dir * step, 0, maxScroll);
    return {
      targetLogical: target,
      targetScrollLeft: logicalToPhysicalScrollLeft(metrics, target),
      moved: Math.abs(target - pos) > 1,
      atBoundary: false,
      boundaryDir: 0
    };
  }

  function restoreAxisAttributes() {
    var html = state.axisStampedHtml;
    if (html) {
      if (state.prevHtmlAxisAttr === null) {
        if (html.removeAttribute) html.removeAttribute(AXIS_ATTR);
      } else if (html.setAttribute) {
        html.setAttribute(AXIS_ATTR, state.prevHtmlAxisAttr);
      }
      state.axisStampedHtml = null;
      state.prevHtmlAxisAttr = null;
    }
    var body = state.axisStampedBody;
    if (body) {
      if (state.prevBodyAxisAttr === null) {
        if (body.removeAttribute) body.removeAttribute(AXIS_ATTR);
      } else if (body.setAttribute) {
        body.setAttribute(AXIS_ATTR, state.prevBodyAxisAttr);
      }
      state.axisStampedBody = null;
      state.prevBodyAxisAttr = null;
    }
  }

  function syncAxisAttributes(doc, axisInfo) {
    restoreAxisAttributes();
    if (!doc || !axisInfo || !axisInfo.isVertical) return;
    var html = doc.documentElement;
    var body = doc.body;
    if (html && html.setAttribute) {
      state.axisStampedHtml = html;
      state.prevHtmlAxisAttr = html.hasAttribute && html.hasAttribute(AXIS_ATTR) ? html.getAttribute(AXIS_ATTR) : null;
      html.setAttribute(AXIS_ATTR, axisInfo.axis);
    }
    if (body && body.setAttribute) {
      state.axisStampedBody = body;
      state.prevBodyAxisAttr = body.hasAttribute && body.hasAttribute(AXIS_ATTR) ? body.getAttribute(AXIS_ATTR) : null;
      body.setAttribute(AXIS_ATTR, axisInfo.axis);
    }
  }

  function isFixedLayoutDocument(doc) {
    var d = doc || global.document;
    if (!d || !d.head) return false;
    var html = d.documentElement;
    var body = d.body;
    if (html && html.getAttribute && (html.getAttribute('data-lexi-fixed-layout') === '1' || html.getAttribute('data-fxl') === '1')) {
      return true;
    }
    if (body && body.getAttribute && (body.getAttribute('data-lexi-fixed-layout') === '1' || body.getAttribute('data-fxl') === '1')) {
      return true;
    }
    var metas = d.head.querySelectorAll ? d.head.querySelectorAll('meta') : [];
    for (var i = 0; i < metas.length; i++) {
      var m = metas[i];
      if (!m || !m.getAttribute) continue;
      var name = String(m.getAttribute('name') || m.getAttribute('property') || '').trim().toLowerCase();
      var content = String(m.getAttribute('content') || '').trim().toLowerCase();
      if (name === 'rendition:layout' && content === 'pre-paginated') return true;
      if (name === 'viewport' && /(?:^|[,\s])width\s*=\s*\d+/i.test(content) && /(?:^|[,\s])height\s*=\s*\d+/i.test(content)) {
        return true;
      }
    }
    return false;
  }

  function restoreVerticalOverrideAttrs() {
    var html = state.overrideStampedHtml;
    if (html) {
      if (state.prevHtmlOverrideAttr === null) {
        if (html.removeAttribute) html.removeAttribute(VERTICAL_OVERRIDE_ATTR);
      } else if (html.setAttribute) {
        html.setAttribute(VERTICAL_OVERRIDE_ATTR, state.prevHtmlOverrideAttr);
      }
      state.overrideStampedHtml = null;
      state.prevHtmlOverrideAttr = null;
    }
    var body = state.overrideStampedBody;
    if (body) {
      if (state.prevBodyOverrideAttr === null) {
        if (body.removeAttribute) body.removeAttribute(VERTICAL_OVERRIDE_ATTR);
      } else if (body.setAttribute) {
        body.setAttribute(VERTICAL_OVERRIDE_ATTR, state.prevBodyOverrideAttr);
      }
      state.overrideStampedBody = null;
      state.prevBodyOverrideAttr = null;
    }
  }

  function syncVerticalOverrideAttrs(doc, active) {
    restoreVerticalOverrideAttrs();
    if (!doc || !active) return;
    var html = doc.documentElement;
    var body = doc.body;
    if (html && html.setAttribute) {
      state.overrideStampedHtml = html;
      state.prevHtmlOverrideAttr = html.hasAttribute && html.hasAttribute(VERTICAL_OVERRIDE_ATTR) ? html.getAttribute(VERTICAL_OVERRIDE_ATTR) : null;
      html.setAttribute(VERTICAL_OVERRIDE_ATTR, 'horizontal');
    }
    if (body && body.setAttribute) {
      state.overrideStampedBody = body;
      state.prevBodyOverrideAttr = body.hasAttribute && body.hasAttribute(VERTICAL_OVERRIDE_ATTR) ? body.getAttribute(VERTICAL_OVERRIDE_ATTR) : null;
      body.setAttribute(VERTICAL_OVERRIDE_ATTR, 'horizontal');
    }
  }

  function ensureHorizontalForVerticalStyle(doc) {
    var d = doc || global.document;
    var parent = d && (d.head || d.documentElement);
    if (!parent) return;
    var el = d.getElementById ? d.getElementById(HORIZONTAL_VERTICAL_STYLE_ID) : null;
    if (!el) {
      el = d.createElement('style');
      el.id = HORIZONTAL_VERTICAL_STYLE_ID;
    }
    var css =
      'html[' + VERTICAL_OVERRIDE_ATTR + '="horizontal"],' +
      'body[' + VERTICAL_OVERRIDE_ATTR + '="horizontal"],' +
      'body[' + VERTICAL_OVERRIDE_ATTR + '="horizontal"] :not(rt):not(rp):not(svg):not(svg *){' +
        'writing-mode:horizontal-tb!important;-webkit-writing-mode:horizontal-tb!important;}';
    if (el.textContent !== css) el.textContent = css;
    if (el.parentNode !== parent || parent.lastChild !== el) parent.appendChild(el);
  }

  function removeHorizontalForVerticalStyle(doc) {
    var d = doc || global.document;
    var el = d && d.getElementById ? d.getElementById(HORIZONTAL_VERTICAL_STYLE_ID) : null;
    if (el && el.parentNode) el.parentNode.removeChild(el);
  }

  function detectNaturalDocumentAxis(doc) {
    var d = doc || global.document;
    var overrideEl = d && d.getElementById ? d.getElementById(HORIZONTAL_VERTICAL_STYLE_ID) : null;
    var hadOverride = !!(overrideEl && overrideEl.parentNode);
    var prevParent = hadOverride ? overrideEl.parentNode : null;
    var prevNext = hadOverride ? overrideEl.nextSibling : null;
    var html = d && d.documentElement;
    var body = d && d.body;
    var hadHtmlAttr = !!(html && html.hasAttribute && html.hasAttribute(VERTICAL_OVERRIDE_ATTR));
    var prevHtmlVal = hadHtmlAttr ? html.getAttribute(VERTICAL_OVERRIDE_ATTR) : null;
    var hadBodyAttr = !!(body && body.hasAttribute && body.hasAttribute(VERTICAL_OVERRIDE_ATTR));
    var prevBodyVal = hadBodyAttr ? body.getAttribute(VERTICAL_OVERRIDE_ATTR) : null;
    if (hadHtmlAttr && html.removeAttribute) html.removeAttribute(VERTICAL_OVERRIDE_ATTR);
    if (hadBodyAttr && body.removeAttribute) body.removeAttribute(VERTICAL_OVERRIDE_ATTR);
    if (hadOverride && prevParent && prevParent.removeChild) {
      try { prevParent.removeChild(overrideEl); } catch (e) {}
    }
    var naturalInfo = detectDocumentAxis(d);
    if (hadHtmlAttr && html.setAttribute) html.setAttribute(VERTICAL_OVERRIDE_ATTR, prevHtmlVal);
    if (hadBodyAttr && body.setAttribute) body.setAttribute(VERTICAL_OVERRIDE_ATTR, prevBodyVal);
    if (hadOverride && prevParent) {
      try {
        if (typeof prevParent.insertBefore === 'function') prevParent.insertBefore(overrideEl, prevNext || null);
        else if (typeof prevParent.appendChild === 'function') prevParent.appendChild(overrideEl);
      } catch (e) {}
    }
    return naturalInfo;
  }

  function emitChapterAxisInfo(naturalAxis, effectiveAxis, overrideActive, isFixedLayout) {
    var token = docToken();
    var key = [token, naturalAxis, effectiveAxis, !!overrideActive, !!isFixedLayout].join(':');
    if (state.lastAxisInfoKey === key) return;
    state.lastAxisInfoKey = key;
    var b = global.LexiBridge;
    if (b && typeof b.onChapterAxisInfo === 'function') {
      try {
        b.onChapterAxisInfo(naturalAxis, effectiveAxis, !!overrideActive, !!isFixedLayout, token);
      } catch (e) {}
    }
  }

  function verticalScrollElement() {
    var doc = global.document;
    if (!doc) return null;
    return doc.scrollingElement || doc.documentElement || doc.body || null;
  }

  function probeVerticalOriginMode(el, axis) {
    if (axis !== 'vertical-rl') return 'positive-ltr';
    if (!el) return 'negative';
    var clientW = el.clientWidth || (global.document && global.document.documentElement && global.document.documentElement.clientWidth) || global.innerWidth || 1;
    var scrollW = el.scrollWidth || clientW;
    if (el.scrollLeft < -0.5) return 'negative';
    var maxScroll = Math.max(0, scrollW - clientW);
    if (maxScroll <= 4) return state.vertical.originMode === 'auto' ? 'negative' : state.vertical.originMode;
    // Already shifted positively inside a scrollable vertical-rl root -> legacy positive RTL.
    if (el.scrollLeft > maxScroll * 0.5) return 'positive-rtl';
    if (state.vertical.originMode !== 'auto') return state.vertical.originMode;
    try {
      var prev = el.scrollLeft;
      el.scrollLeft = -1;
      if (el.scrollLeft < -0.1) {
        el.scrollLeft = prev;
        return 'negative';
      }
      el.scrollLeft = 1;
      var movedPos = el.scrollLeft > 0.1;
      el.scrollLeft = prev;
      if (movedPos && prev === maxScroll) return 'positive-rtl';
      if (movedPos) return 'positive-ltr';
      return 'negative';
    } catch (e) {
      return 'negative';
    }
  }

  function ensureVerticalStyle(doc, cfg) {
    var parent = doc && (doc.head || doc.documentElement);
    if (!parent) return;
    var el = doc.getElementById(VERTICAL_STYLE_ID);
    if (!el) {
      el = doc.createElement('style');
      el.id = VERTICAL_STYLE_ID;
    }
    var mTop = (cfg && isFinite(cfg.marginTopPx)) ? Math.max(0, Math.round(cfg.marginTopPx)) : state.vertical.marginTopPx;
    var mBottom = (cfg && isFinite(cfg.marginBottomPx)) ? Math.max(0, Math.round(cfg.marginBottomPx)) : state.vertical.marginBottomPx;
    var mLeft = (cfg && isFinite(cfg.marginLeftPx)) ? Math.max(0, Math.round(cfg.marginLeftPx)) : state.vertical.marginLeftPx;
    var mRight = (cfg && isFinite(cfg.marginRightPx)) ? Math.max(0, Math.round(cfg.marginRightPx)) : state.vertical.marginRightPx;
    state.vertical.marginTopPx = mTop;
    state.vertical.marginBottomPx = mBottom;
    state.vertical.marginLeftPx = mLeft;
    state.vertical.marginRightPx = mRight;
    var css =
      'html[' + AXIS_ATTR + '^="vertical"]{' +
        'overflow-x:auto!important;overflow-y:hidden!important;' +
        'height:100%!important;width:100vw!important;margin:0!important;padding:0!important;' +
        'box-sizing:border-box!important;' +
        'touch-action:pan-x pinch-zoom!important;' +
        'overscroll-behavior-x:contain!important;overscroll-behavior-y:none!important;}' +
      'body[' + AXIS_ATTR + '^="vertical"]{' +
        'position:static!important;transform:none!important;' +
        'box-sizing:border-box!important;' +
        'height:calc(100vh - ' + (mTop + mBottom) + 'px)!important;' +
        'min-height:0!important;max-height:none!important;' +
        'width:auto!important;max-width:none!important;' +
        'margin:' + mTop + 'px 0 ' + mBottom + 'px 0!important;' +
        'padding:0 ' + mRight + 'px 0 ' + mLeft + 'px!important;' +
        'column-width:auto!important;-webkit-column-width:auto!important;column-count:auto!important;' +
        'overflow:visible!important;overflow-x:visible!important;overflow-y:visible!important;' +
        'touch-action:pan-x pinch-zoom!important;}' +
      'body[' + AXIS_ATTR + '^="vertical"] p,body[' + AXIS_ATTR + '^="vertical"] li,' +
      'body[' + AXIS_ATTR + '^="vertical"] blockquote,body[' + AXIS_ATTR + '^="vertical"] dd,' +
      'body[' + AXIS_ATTR + '^="vertical"] dt,body[' + AXIS_ATTR + '^="vertical"] h1,' +
      'body[' + AXIS_ATTR + '^="vertical"] h2,body[' + AXIS_ATTR + '^="vertical"] h3,' +
      'body[' + AXIS_ATTR + '^="vertical"] h4,body[' + AXIS_ATTR + '^="vertical"] h5,' +
      'body[' + AXIS_ATTR + '^="vertical"] h6{' +
        'width:auto!important;max-width:none!important;transform:none!important;font-stretch:normal!important;}';
    if (el.textContent !== css) el.textContent = css;
    if (el.parentNode !== parent || parent.lastChild !== el) parent.appendChild(el);
  }

  function removeVerticalStyle(doc) {
    var d = doc || global.document;
    var el = d && d.getElementById ? d.getElementById(VERTICAL_STYLE_ID) : null;
    if (el && el.parentNode) el.parentNode.removeChild(el);
  }

  function getVerticalMetrics() {
    var el = verticalScrollElement();
    var doc = global.document;
    var clientW = (el && el.clientWidth) || (doc && doc.documentElement && doc.documentElement.clientWidth) || global.innerWidth || 1;
    var bodySw = (doc && doc.body && doc.body.scrollWidth) || 0;
    var elSw = (el && el.scrollWidth) || 0;
    // Only the scrolling element's extent is reachable via scrollLeft.
    // Body overflow may include a padded/oversized child outside that range.
    var scrollW = Math.max(clientW, elSw > 0 ? elSw : bodySw);
    var scrollLeft = el && isFinite(el.scrollLeft) ? el.scrollLeft : (isFinite(global.scrollX) ? global.scrollX : 0);
    var metrics = computeLogicalScrollMetrics({
      axis: state.vertical.axis,
      clientWidth: clientW,
      scrollWidth: scrollW,
      scrollLeft: scrollLeft,
      originMode: state.vertical.originMode
    });
    if (state.vertical.originMode === 'auto' && metrics.originMode) {
      state.vertical.originMode = metrics.originMode;
    }
    return metrics;
  }

  function findVerticalVisibleSentenceIndex() {
    var doc = global.document;
    if (!doc || !doc.body || !doc.body.querySelectorAll) return -1;
    var vpW = (doc.documentElement && doc.documentElement.clientWidth) || global.innerWidth || 1;
    var vpH = (doc.documentElement && doc.documentElement.clientHeight) || global.innerHeight || 1;
    var isRl = state.vertical.axis === 'vertical-rl';
    var nodes = doc.body.querySelectorAll('.lexi-s[data-idx]');
    var bestIdx = -1;
    var bestEdge = isRl ? -Infinity : Infinity;
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (!n.getBoundingClientRect) continue;
      var rects = n.getClientRects ? n.getClientRects() : null;
      var list = (rects && rects.length > 0) ? rects : [n.getBoundingClientRect()];
      for (var j = 0; j < list.length; j++) {
        var r = list[j];
        if (!(r && r.right > 0 && r.left < vpW && r.bottom > 0 && r.top < vpH && r.right > r.left && r.bottom > r.top)) continue;
        var parsed = parseInt(n.getAttribute('data-idx'), 10);
        if (!isFinite(parsed) || parsed < 0) continue;
        if (isRl) {
          if (r.right > bestEdge) { bestEdge = r.right; bestIdx = parsed; }
        } else {
          if (r.left < bestEdge) { bestEdge = r.left; bestIdx = parsed; }
        }
      }
    }
    return bestIdx;
  }

  function emitVerticalAxis(axis, renderer) {
    var b = global.LexiBridge;
    if (!b || typeof b.onRendererAxisChanged !== 'function') return;
    var token = docToken();
    try { b.onRendererAxisChanged(axis, renderer, token); } catch (e) {}
  }

  function cancelVerticalReports() {
    var v = state.vertical;
    if (v.positionFrame !== null && typeof global.cancelAnimationFrame === 'function') {
      global.cancelAnimationFrame(v.positionFrame);
    }
    if (v.settleTimer !== null && typeof global.clearTimeout === 'function') {
      global.clearTimeout(v.settleTimer);
    }
    v.positionFrame = null;
    v.settleTimer = null;
  }

  function emitVerticalPosition(fromScroll) {
    var v = state.vertical;
    if (!v.active) return null;
    // Restore, programmatic navigation and explicit position probes remain synchronous.
    if (!fromScroll) cancelVerticalReports();
    var m = getVerticalMetrics();
    v.lastLogicalPos = m.logicalPos;
    v.lastLogicalMax = m.logicalMax;
    v.lastRatio = m.ratio;
    v.lastPage = m.page;
    v.lastTotal = m.total;
    var ratioToReport = v.savedRatio !== null ? v.savedRatio : m.ratio;
    var token = docToken();
    var key = [token, m.axis, m.originMode, m.logicalPos, m.logicalMax, m.page, m.total, ratioToReport].join(':');
    if (fromScroll && key === v.lastPositionKey) return m;
    v.lastPositionKey = key;
    var b = global.LexiBridge;
    if (b) {
      if (typeof b.onLogicalScrollChanged === 'function') {
        try {
          b.onLogicalScrollChanged(
            Math.round(m.logicalPos),
            Math.round(m.logicalMax),
            ratioToReport,
            m.page,
            m.total,
            m.axis,
            m.originMode,
            token
          );
        } catch (e) {}
      }
      if (v.isPagedHost && typeof b.onPagedPositionChanged === 'function') {
        // Sentence rectangles are expensive on long chapters. Flow does not need
        // this scan at all; Paged samples during motion and publishes the exact
        // final sentence once scrolling settles.
        var now = Date.now();
        var canSample = !fromScroll || now - v.lastPagedSampleAt >= 80 ||
          typeof global.setTimeout !== 'function' || typeof global.clearTimeout !== 'function';
        if (canSample) {
          v.lastPagedSampleAt = now;
          try {
            b.onPagedPositionChanged(m.page, m.total, ratioToReport, findVerticalVisibleSentenceIndex(), token);
          } catch (e) {}
        }
        if (fromScroll && typeof global.setTimeout === 'function' && typeof global.clearTimeout === 'function') {
          if (v.settleTimer !== null) global.clearTimeout(v.settleTimer);
          v.settleTimer = global.setTimeout(function () {
            v.settleTimer = null;
            if (v.active && docToken() === token) emitVerticalPosition();
          }, 90);
        }
      }
    }
    return m;
  }

  function scheduleVerticalPosition() {
    var v = state.vertical;
    if (!v.active || v.positionFrame !== null) return;
    if (typeof global.requestAnimationFrame !== 'function') {
      emitVerticalPosition(true);
      return;
    }
    v.positionFrame = global.requestAnimationFrame(function () {
      v.positionFrame = null;
      emitVerticalPosition(true);
    });
  }

  function scrollToPhysicalX(targetLeft, behavior) {
    var el = verticalScrollElement();
    if (!el) return;
    var opts = { left: targetLeft, top: 0, behavior: behavior || 'instant' };
    try {
      if (typeof el.scrollTo === 'function') el.scrollTo(opts);
      else el.scrollLeft = targetLeft;
    } catch (e) {
      try { el.scrollLeft = targetLeft; } catch (e2) {}
    }
  }

  function verticalActivate(axisInfo, cfg) {
    var doc = global.document;
    if (!doc || !doc.body || !axisInfo || !axisInfo.isVertical) return false;
    state.vertical.active = true;
    state.vertical.axis = axisInfo.axis;
    state.vertical.isPagedHost = !!(cfg && cfg.isPaged) || !!global.__lexiPagedMode;
    syncAxisAttributes(doc, axisInfo);
    ensureVerticalStyle(doc, cfg);
    var el = verticalScrollElement();
    var detected = probeVerticalOriginMode(el, axisInfo.axis);
    if (detected) state.vertical.originMode = detected;
    if (!state.vertical.scrollListener) {
      state.vertical.scrollListener = function (event) {
        if (!state.vertical.active) return;
        // Document capture also sees nested table/image scrolls; those must not
        // change the root chapter's saved position or trigger redundant scans.
        var target = event && event.target;
        if (target && target !== global && target !== doc &&
            target !== verticalScrollElement() && target !== doc.body) return;
        state.vertical.savedRatio = null;
        scheduleVerticalPosition();
      };
      try {
        global.addEventListener('scroll', state.vertical.scrollListener, { passive: true });
      } catch (e) {}
      try {
        if (doc && typeof doc.addEventListener === 'function') {
          doc.addEventListener('scroll', state.vertical.scrollListener, { passive: true, capture: true });
        }
      } catch (e) {}
    }
    if (!state.vertical.resizeListener) {
      state.vertical.resizeListener = function () {
        if (!state.vertical.active) return;
        state.vertical.lastPositionKey = null;
        scheduleVerticalPosition();
      };
      try {
        global.addEventListener('resize', state.vertical.resizeListener, { passive: true });
      } catch (e) {}
    }
    var token = docToken();
    if (state.vertical.notifiedToken !== token + ':' + axisInfo.axis) {
      state.vertical.notifiedToken = token + ':' + axisInfo.axis;
      emitVerticalAxis(axisInfo.axis, 'LOGICAL_SCROLLER_X');
    }
    emitVerticalPosition();
    return true;
  }

  function verticalDeactivate() {
    var wasActive = state.vertical.active;
    var prevAxis = state.vertical.axis;
    state.vertical.active = false;
    cancelVerticalReports();
    state.vertical.lastPositionKey = null;
    state.vertical.lastPagedSampleAt = -Infinity;
    state.vertical.savedRatio = null;
    state.vertical.originMode = 'auto';
    state.vertical.notifiedToken = null;
    if (state.vertical.scrollListener) {
      try { global.removeEventListener('scroll', state.vertical.scrollListener); } catch (e) {}
      try {
        if (global.document && typeof global.document.removeEventListener === 'function') {
          global.document.removeEventListener('scroll', state.vertical.scrollListener, { capture: true });
        }
      } catch (e) {}
      state.vertical.scrollListener = null;
    }
    if (state.vertical.resizeListener) {
      try { global.removeEventListener('resize', state.vertical.resizeListener); } catch (e) {}
      state.vertical.resizeListener = null;
    }
    removeVerticalStyle(global.document);
    restoreAxisAttributes();
    if (wasActive) {
      var axisNow = detectDocumentAxis(global.document);
      var rendererNow = state.vertical.isPagedHost ? 'HORIZONTAL_PAGED' : 'HORIZONTAL_FLOW';
      emitVerticalAxis(axisNow.axis || prevAxis, rendererNow);
    }
  }

  // Matches ReaderEffectiveRenderer.kt; bridge positions are rounded CSS px.
  var VERTICAL_PULL_EDGE_TOLERANCE_PX = 6;

  var verticalApi = {
    isActive: function () { return !!state.vertical.active; },
    activate: verticalActivate,
    deactivate: verticalDeactivate,
    getMetrics: getVerticalMetrics,
    canCrossBoundary: function (delta, expectedToken) {
      if (!state.vertical.active || (delta !== -1 && delta !== 1) ||
          (expectedToken != null && String(expectedToken) !== docToken())) return false;
      var m = getVerticalMetrics();
      // Use exactly the integer coordinates that native receives via the bridge.
      // Rounding the *distance* instead would diverge for fractional extents.
      var pos = Math.round(m.logicalPos);
      var max = Math.round(m.logicalMax);
      var remaining = delta < 0 ? pos : Math.max(0, max - pos);
      if (remaining <= VERTICAL_PULL_EDGE_TOLERANCE_PX) return true;
      // Native sampled a stale edge and intercepted the gesture. Refresh its
      // cached logical position now (only on the failed committed pull) so the
      // next drag remains ordinary scrolling until it actually reaches the edge.
      emitVerticalPosition();
      return false;
    },
    getRatio: function () { return getVerticalMetrics().ratio; },
    getSavedRatio: function () {
      return state.vertical.savedRatio !== null ? state.vertical.savedRatio : getVerticalMetrics().ratio;
    },
    getVisibleSentenceIndex: findVerticalVisibleSentenceIndex,
    emitPosition: emitVerticalPosition,
    goToLogicalPos: function (pos, behavior) {
      if (!state.vertical.active) return null;
      var m = getVerticalMetrics();
      var clamped = clampNum(pos, 0, m.logicalMax);
      state.vertical.savedRatio = null;
      scrollToPhysicalX(logicalToPhysicalScrollLeft(m, clamped), behavior || 'instant');
      return emitVerticalPosition();
    },
    goToRatio: function (ratio, behavior) {
      if (!state.vertical.active) return null;
      var r = clampNum(typeof ratio === 'number' && isFinite(ratio) ? ratio : 0, 0, 1);
      var m = getVerticalMetrics();
      state.vertical.savedRatio = r;
      scrollToPhysicalX(logicalToPhysicalScrollLeft(m, Math.round(m.logicalMax * r)), behavior || 'instant');
      return emitVerticalPosition();
    },
    goToPage: function (pageIdx, behavior) {
      if (!state.vertical.active) return null;
      var m = getVerticalMetrics();
      var target = clampNum(Math.round(pageIdx || 0), 0, Math.max(0, m.total - 1));
      var logicalTarget = target >= m.total - 1 ? m.logicalMax : Math.min(m.logicalMax, target * m.clientWidth);
      state.vertical.savedRatio = null;
      scrollToPhysicalX(logicalToPhysicalScrollLeft(m, logicalTarget), behavior || 'instant');
      return emitVerticalPosition();
    },
    step: function (delta, overlapPx, behavior) {
      if (!state.vertical.active) return { moved: false, atBoundary: false, boundaryDir: 0 };
      var m = getVerticalMetrics();
      var plan = logicalStepTarget(m, delta, overlapPx);
      if (plan.moved) {
        state.vertical.savedRatio = null;
        scrollToPhysicalX(plan.targetScrollLeft, behavior || 'smooth');
        emitVerticalPosition();
      }
      return plan;
    },
    scrollToElement: function (el, inlineAlign, behavior) {
      if (!state.vertical.active || !el) return false;
      state.vertical.savedRatio = null;
      try {
        if (typeof el.scrollIntoView === 'function') {
          el.scrollIntoView({ behavior: behavior || 'instant', inline: inlineAlign || 'start', block: 'nearest' });
          emitVerticalPosition();
          return true;
        }
      } catch (e) {}
      return false;
    },
    revealSentence: function (idx, behavior) {
      var doc = global.document;
      if (!state.vertical.active || !doc || !(idx >= 0)) return false;
      var el = doc.querySelector('.lexi-s[data-idx="' + idx + '"]');
      if (!el) return false;
      return verticalApi.scrollToElement(el, 'start', behavior || 'instant');
    },
    getState: function () {
      var m = getVerticalMetrics();
      return {
        active: !!state.vertical.active,
        axis: m.axis,
        originMode: m.originMode,
        logicalPos: m.logicalPos,
        logicalMax: m.logicalMax,
        ratio: m.ratio,
        savedRatio: verticalApi.getSavedRatio(),
        page: m.page,
        total: m.total
      };
    }
  };

  /* ====================================================================== */
  /* 7. PUBLIC API                                                          */
  /* ====================================================================== */

  function restore() {
    restoreBucket(state.edits.overflow);
    restoreBucket(state.edits.tocGutter);
    restoreBucket(state.edits.contrast);
    restoreBucket(state.edits.numeric);
    restoreAttributes(state.markedSurfaces, LOCAL_SURFACE_ATTR);
    restoreAttributes(state.markedHScroll, HSCROLL_ATTR);
    restorePagedFragmentation();
    restoreDirAttribute();
    verticalDeactivate();
    removeHorizontalForVerticalStyle(global.document);
    restoreVerticalOverrideAttrs();
    state.lastNaturalAxis = 'horizontal-ltr';
    state.lastEffectiveAxis = 'horizontal-ltr';
    state.lastHorizontalOverrideActive = false;
    state.lastIsFixedLayout = false;
    state.lastAxisInfoKey = null;
  }

  function apply(config) {
    var doc = global.document;
    var root = doc && doc.body;
    if (!root) return state.lastStats;
    var cfg = config || global.__lexiCompatConfig || {};
    var isPaged = !!cfg.isPaged || !!global.__lexiPagedMode;

    ensureCompatStyle(doc);
    installScrollGestureGuard();
    var naturalInfo = detectNaturalDocumentAxis(doc);
    var isFixed = isFixedLayoutDocument(doc);
    var wantsHorizontalForVertical = cfg.horizontalForVerticalChapters === true;
    var applyHorizontalOverride = !!(naturalInfo.isVertical && !isFixed && wantsHorizontalForVertical);

    if (applyHorizontalOverride) {
      syncVerticalOverrideAttrs(doc, true);
      ensureHorizontalForVerticalStyle(doc);
      if (state.vertical.active) verticalDeactivate();
    } else {
      removeHorizontalForVerticalStyle(doc);
      restoreVerticalOverrideAttrs();
    }

    var axisInfo = applyHorizontalOverride
      ? {
          axis: naturalInfo.direction === 'rtl' ? 'horizontal-rtl' : 'horizontal-ltr',
          writingMode: 'horizontal-tb',
          direction: naturalInfo.direction,
          isRtl: naturalInfo.direction === 'rtl',
          isVertical: false
        }
      : naturalInfo;

    state.lastNaturalAxis = naturalInfo.axis;
    state.lastEffectiveAxis = axisInfo.axis;
    state.lastHorizontalOverrideActive = applyHorizontalOverride;
    state.lastIsFixedLayout = isFixed;
    syncBodyDirAttribute(doc, axisInfo);
    emitChapterAxisInfo(naturalInfo.axis, axisInfo.axis, applyHorizontalOverride, isFixed);

    // Re-evaluate after theme/settings updates; never retain Flow edits in Paged or vertical.
    restoreBucket(state.edits.tocGutter);
    if (!isPaged && !axisInfo.isVertical) repairFlowTocGutter(root, cfg);

    // S1: Numeric link chip preservation (Flow measures & fixes overflow; Paged preserves box model).
    repairNumericLinks(root, !isPaged && !axisInfo.isVertical);

    // S2: Readable publisher foreground/background pairs in both Flow & Paged.
    repairContrast(root, cfg);

    // Phase 3B: Vertical root chapters use LOGICAL_SCROLLER_X instead of horizontal overflow clamping.
    if (axisInfo.isVertical) {
      restoreBucket(state.edits.overflow);
      restoreAttributes(state.markedHScroll, HSCROLL_ATTR);
      restorePagedFragmentation();
      verticalActivate(axisInfo, cfg);
      return getState();
    }
    if (state.vertical.active) verticalDeactivate();

    // S3: Flow-only measured horizontal overflow repairs (min-width, table wrap/scroll, pre scroll).
    if (!isPaged) {
      restorePagedFragmentation();
      repairFlowOverflow(root);
    } else {
      restoreBucket(state.edits.overflow);
      restoreAttributes(state.markedHScroll, HSCROLL_ATTR);
      state.lastStats.minWidthFixed = 0;
      state.lastStats.tablesWrapped = 0;
      state.lastStats.tablesScrolled = 0;
      state.lastStats.preScrolled = 0;
    }
    return getState();
  }

  function getState() {
    return {
      numericMarked: state.lastStats.numericMarked,
      numericFixed: state.lastStats.numericFixed,
      localSurfaces: state.lastStats.localSurfaces,
      contrastFixed: state.lastStats.contrastFixed,
      minWidthFixed: state.lastStats.minWidthFixed,
      tablesWrapped: state.lastStats.tablesWrapped,
      tablesScrolled: state.lastStats.tablesScrolled,
      preScrolled: state.lastStats.preScrolled,
      fragmentedBlocks: state.lastStats.fragmentedBlocks,
      oversizedRows: state.lastStats.oversizedRows,
      unresolved: state.lastStats.unresolved,
      verticalActive: !!state.vertical.active,
      axis: state.vertical.active ? state.vertical.axis : state.lastEffectiveAxis,
      naturalAxis: state.lastNaturalAxis,
      horizontalOverrideActive: !!state.lastHorizontalOverrideActive,
      isFixedLayout: !!state.lastIsFixedLayout
    };
  }

  var axisApi = {
    detectDocumentAxis: detectDocumentAxis,
    computeHorizontalStripMetrics: computeHorizontalStripMetrics,
    pageContentOrigin: pageContentOrigin,
    pageTranslateX: pageTranslateX,
    screenToContentX: screenToContentX,
    logicalPageForRect: logicalPageForRect,
    logicalBandForRect: logicalBandForRect,
    shouldCommitDirectionalTurn: shouldCommitDirectionalTurn,
    computeLogicalScrollMetrics: computeLogicalScrollMetrics,
    logicalToPhysicalScrollLeft: logicalToPhysicalScrollLeft,
    remainingLogicalDistance: remainingLogicalDistance,
    logicalStepTarget: logicalStepTarget
  };

  var api = {
    installed: true,
    apply: apply,
    restore: restore,
    getState: getState,
    markNumericLinks: markNumericLinks,
    repairNumericLinks: repairNumericLinks,
    repairContrast: repairContrast,
    repairFlowOverflow: repairFlowOverflow,
    repairMeasuredMinWidths: repairMeasuredMinWidths,
    repairPagedFragmentation: repairPagedFragmentation,
    restorePagedFragmentation: restorePagedFragmentation,
    isPointInHorizontalScroller: isPointInHorizontalScroller,
    detectDocumentAxis: detectDocumentAxis,
    axis: axisApi,
    vertical: verticalApi,
    _pure: {
      parseColor: parseColor,
      parseGradientColor: parseGradientColor,
      compositeColor: compositeColor,
      relativeLuminance: relativeLuminance,
      contrastRatio: contrastRatio,
      pickReadableColor: pickReadableColor,
      pickReadableLinkColor: pickReadableLinkColor,
      isNumericChipText: isNumericChipText,
      isDenseNumericNav: isDenseNumericNav,
      hasDenseNumericNav: hasDenseNumericNav,
      flowTocTargets: flowTocTargets,
      shouldFragmentBlock: shouldFragmentBlock,
      detectDocumentAxis: detectDocumentAxis,
      detectNaturalDocumentAxis: detectNaturalDocumentAxis,
      isFixedLayoutDocument: isFixedLayoutDocument,
      computeHorizontalStripMetrics: computeHorizontalStripMetrics,
      pageContentOrigin: pageContentOrigin,
      pageTranslateX: pageTranslateX,
      screenToContentX: screenToContentX,
      logicalPageForRect: logicalPageForRect,
      logicalBandForRect: logicalBandForRect,
      shouldCommitDirectionalTurn: shouldCommitDirectionalTurn,
      computeLogicalScrollMetrics: computeLogicalScrollMetrics,
      logicalToPhysicalScrollLeft: logicalToPhysicalScrollLeft,
      remainingLogicalDistance: remainingLogicalDistance,
      logicalStepTarget: logicalStepTarget,
      rgbToHex: rgbToHex
    }
  };

  global.LexiAxis = axisApi;
  global.LexiVerticalScroller = verticalApi;
  global.LexiCompat = api;
  global.lexiApplyCompatibility = apply;
  global.__lexiIsInHorizontalScroller = isPointInHorizontalScroller;
})(typeof window !== 'undefined' ? window : globalThis);
