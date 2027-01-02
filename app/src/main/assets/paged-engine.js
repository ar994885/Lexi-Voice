/**
 * paged-engine.js — v2.1
 *
 * The page-turn engine for Paged mode. Self-contained: pagination, gestures and
 * animation all live here, and PagedReader.kt mounts it as the only script in the
 * page. Continuous Flow does not load it.
 *
 * Layout is CSS multi-column inside a viewport-locked body; a page turn is a
 * translate3d step, never a scroll. See section 2 for the tunables and section 12
 * for the API the Kotlin side calls.
 */

(function (global) {
  'use strict';

  if (global.LexiPaged && global.LexiPaged.installed) return;

  /* ====================================================================== */
  /* 1. GEOMETRY — the page-curl maths                                   */
  /* ====================================================================== */

  function clamp(val, min, max) {
    return Math.min(max, Math.max(min, val));
  }

  /**
   * A cylindrical, corner-tilted page curl, driven directly by finger
   * drag progress (0..1) and the vertical position of the finger (0..1).
   *
   * Every number below is a % of the reader box, so the geometry is resolution
   * independent. The constants (34, 0.72, 28, 32, 1.15, 0.92) are tuned by hand and
   * are kept exactly as-is: they are what makes the paper feel like paper.
   */
  function computePageCurlGeometry(direction, rawProgress, fingerYRatio) {
    var p = clamp(rawProgress, 0, 1);
    var yRatio = clamp(fingerYRatio == null ? 0.5 : fingerYRatio, 0.05, 0.95);

    // Tapered tilt envelope: peaks mid-turn, settles straight at 0 and 1.
    var envelope = Math.sin(Math.PI * p);
    var tilt = (yRatio - 0.5) * 34 * envelope;

    // Spine crease, a straight line from the top edge to the bottom edge.
    var baseFoldX = direction === 'next' ? (1 - p) * 100 : p * 100;
    var topFoldX = clamp(baseFoldX + tilt, 0, 100);
    var bottomFoldX = clamp(baseFoldX - tilt, 0, 100);

    // Curled flap width: grows fast at the start, peaks ~28% mid-turn, tapers out.
    var flapWidthPercent = clamp(Math.sin(Math.PI * Math.pow(p, 0.72)) * 28, 0, 32);

    // The curled outer paper edge sits left of the crease for 'next', right for 'prev'.
    var flapOffset = direction === 'next' ? -flapWidthPercent : flapWidthPercent;
    var flapOuterTopX = clamp(topFoldX + flapOffset, 0, 100);
    var flapOuterBottomX = clamp(bottomFoldX + flapOffset, 0, 100);

    var frontClipPath =
      direction === 'next'
        ? 'polygon(0% 0%, ' + topFoldX.toFixed(2) + '% 0%, ' + bottomFoldX.toFixed(2) + '% 100%, 0% 100%)'
        : 'polygon(' + topFoldX.toFixed(2) + '% 0%, 100% 0%, 100% 100%, ' + bottomFoldX.toFixed(2) + '% 100%)';

    var revealedClipPath =
      direction === 'next'
        ? 'polygon(' + topFoldX.toFixed(2) + '% 0%, 100% 0%, 100% 100%, ' + bottomFoldX.toFixed(2) + '% 100%)'
        : 'polygon(0% 0%, ' + topFoldX.toFixed(2) + '% 0%, ' + bottomFoldX.toFixed(2) + '% 100%, 0% 100%)';

    var flapClipPath =
      direction === 'next'
        ? 'polygon(' + flapOuterTopX.toFixed(2) + '% 0%, ' + topFoldX.toFixed(2) + '% 0%, ' +
          bottomFoldX.toFixed(2) + '% 100%, ' + flapOuterBottomX.toFixed(2) + '% 100%)'
        : 'polygon(' + topFoldX.toFixed(2) + '% 0%, ' + flapOuterTopX.toFixed(2) + '% 0%, ' +
          flapOuterBottomX.toFixed(2) + '% 100%, ' + bottomFoldX.toFixed(2) + '% 100%)';

    // The crease is a straight line, so its shadow is a rotated bar. The angle is
    // the line's slope; the sign is flipped so the gradient falls away from paper.
    var dx = bottomFoldX - topFoldX;
    var shadowAngleDeg = Math.atan2(dx, 100) * (180 / Math.PI) * -1;
    var shadowXPercent = (topFoldX + bottomFoldX) / 2;
    var shadowOpacity = clamp(envelope * 1.15, 0, 0.92);

    return {
      direction: direction,
      progress: p,
      topFoldX: topFoldX,
      bottomFoldX: bottomFoldX,
      flapOuterTopX: flapOuterTopX,
      flapOuterBottomX: flapOuterBottomX,
      frontClipPath: frontClipPath,
      flapClipPath: flapClipPath,
      revealedClipPath: revealedClipPath,
      shadowXPercent: shadowXPercent,
      shadowAngleDeg: shadowAngleDeg,
      flapWidthPercent: flapWidthPercent,
      shadowOpacity: shadowOpacity
    };
  }

  /**
   * Commit or spring back, from drag distance + horizontal release velocity
   * (px/ms, negative = leftward).
   */
  function shouldCommitPageTurn(progress, velocityPxPerMs, direction, isRtl) {
    if (global.LexiAxis && typeof global.LexiAxis.shouldCommitDirectionalTurn === 'function') {
      return global.LexiAxis.shouldCommitDirectionalTurn(progress, velocityPxPerMs, direction, !!isRtl);
    }
    var directionalVelocity = isRtl
      ? (direction === 'next' ? velocityPxPerMs : -velocityPxPerMs)
      : (direction === 'next' ? -velocityPxPerMs : velocityPxPerMs);
    if (directionalVelocity >= 0.35) return true;
    if (directionalVelocity <= -0.35) return false;
    return progress >= 0.3;
  }

  /* ====================================================================== */
  /* 2. CONFIG                                                              */
  /* ====================================================================== */

  var CFG = {
    // 'CURL_SHADOW' | 'SLIDE' | 'COVER' | 'SHIFT' | 'FADE' | 'NONE'
    pageAnimation: 'CURL_SHADOW',
    // Full-turn duration in ms, clamped 150..600.
    speedMs: 300,
    // Horizontal margin in px for column-width / column-gap rules.
    marginPx: 20,
    marginLeftPx: null,
    marginRightPx: null,
    marginTopPx: 14,
    marginBottomPx: 14,
    wideSpread: false,
    // Horizontal glyph-width scaling (75..125%, neutral 100%).
    condensePct: 100,
    // progress = |dx| / (viewportWidth * dragGain).
    dragGain: 0.85,
    // Draw the mirrored ghost of the page on the back of the flap.
    ghostText: true,
    // Long press (ms) or a strongly vertical drag hands the gesture to the OS
    // for text selection.
    longPressMs: 340,
    tapSlopPx: 14,
    // Fallback paper colours when the theme background cannot be read.
    paperLight: '#EAE0CE',
    paperDark: '#14171F'
  };

  /* ====================================================================== */
  /* 3. STATE                                                               */
  /* ====================================================================== */

  var S = {
    installed: true,
    version: '2.1',
    enabled: true,
    pageW: 390,
    total: 1,
    index: 0,
    stage: null,
    stageStale: true,
    layers: null,
    clones: null,
    turn: null,
    raf: null,
    pendingLayoutRefresh: false,
    neighborLayoutDirty: false,
    styleAnchor: null,
    viewportAnchor: null,
    measuredViewportW: 0,
    measuredViewportH: 0,
    liveFrame: null,
    compatibility: {cloneSafe: false, reasons: [], corrections: 0, unresolved: false, bands: []},
    compatibilityEdits: [],
    compatibilityAttrs: [],
    compatibilityTableCount: 0,
    compatibilityMedia: [],
    axis: {axis: 'horizontal-ltr', writingMode: 'horizontal-tb', direction: 'ltr', isRtl: false, isVertical: false},
    effectiveRenderer: 'HORIZONTAL_PAGED',
    nativeCompositor: false,
    nativeStage: null,
    lastNativeSequence: 0,
    strip: null,
    pendingNeighbors: {},
    sourceFrame: null,
    layoutRevision: 0,
    holdingChapter: false,
    chapterHoldSequence: 0,
    boundaryAcknowledged: false,
    boundaryRestoreRatio: null,
    boundarySurfacePending: false,
    neighbors: { next: null, prev: null },
    chapters: { hasPrev: null, hasNext: null },
    suppressClickUntil: 0,
    // A restore destination is a durable intent, not an index in a provisional
    // column measurement. Retain it until an actual navigation replaces it.
    restoreRatio: null,
    speechFollowSuppressed: false,
    bg: null,
    vh: 0,
    paper: null,
    bound: false
  };

  function now() {
    return (global.performance && performance.now) ? performance.now() : Date.now();
  }

  function viewportW() {
    var de = document.documentElement;
    return Math.max(1, (de && de.clientWidth) || global.innerWidth || 1);
  }

  function viewportH() {
    if (S.vh) return S.vh;
    var de = document.documentElement;
    S.vh = Math.max(1, (de && de.clientHeight) || global.innerHeight || 1);
    return S.vh;
  }

  /**
   * Exact column-width + column-gap measurement from computed style on <body>.
   */
  // Keep one viewport-wide turn even in a two-column spread.
  // The gap equals left + right; each column step is W / columns.
  function layoutGeometry(width, height, cfg) {
    width = Math.max(1, width || 1);
    height = Math.max(1, height || 1);
    var sideMax = Math.min(64, Math.floor(width / 4));
    var vMax = Math.min(96, Math.floor(height / 4));
    var legacy = Math.max(8, Math.min(64, Math.round(cfg.marginPx || 20)));
    var left = Math.max(0, Math.min(sideMax, cfg.marginLeftPx == null ? legacy : cfg.marginLeftPx));
    var right = Math.max(0, Math.min(sideMax, cfg.marginRightPx == null ? legacy : cfg.marginRightPx));
    var top = Math.max(0, Math.min(vMax, cfg.marginTopPx == null ? 14 : cfg.marginTopPx));
    var bottom = Math.max(0, Math.min(vMax, cfg.marginBottomPx == null ? 14 : cfg.marginBottomPx));
    var columns = cfg.wideSpread && width >= 660 ? 2 : 1;
    var gap = left + right;
    var pct = clamp(Math.round(cfg.condensePct == null ? 100 : cfg.condensePct), 75, 125);
    var scale = pct / 100;
    var inv = 1 / scale;
    var layoutWidth = width * inv;
    var layoutLeft = left * inv;
    var layoutRight = right * inv;
    var layoutGap = gap * inv;
    return {
      left:left,
      right:right,
      top:top,
      bottom:bottom,
      columns:columns,
      gap:gap,
      columnWidth:width/columns-gap,
      pageWidth:width,
      condensePct:pct,
      condenseScale:scale,
      layoutWidth:layoutWidth,
      layoutLeft:layoutLeft,
      layoutRight:layoutRight,
      layoutGap:layoutGap,
      layoutColumnWidth:layoutWidth/columns-layoutGap
    };
  }

  function condenseScale() {
    var pct = clamp(Math.round(CFG.condensePct == null ? 100 : CFG.condensePct), 75, 125);
    return pct / 100;
  }

  function fmtPx(n) {
    return Math.round(n * 1000) / 1000;
  }

  function layoutBodyWidth(visualW) {
    var s = condenseScale();
    return s === 1 ? visualW : fmtPx(visualW / s);
  }

  function detectCurrentAxis() {
    if (global.LexiAxis && typeof global.LexiAxis.detectDocumentAxis === 'function') {
      S.axis = global.LexiAxis.detectDocumentAxis(document);
    } else if (document.body && global.getComputedStyle) {
      var bodyCss = global.getComputedStyle(document.body);
      var wm = String(bodyCss.writingMode || 'horizontal-tb').toLowerCase();
      var dr = String(bodyCss.direction || 'ltr').toLowerCase();
      S.axis = {
        axis: wm !== 'horizontal-tb' ? wm : (dr === 'rtl' ? 'horizontal-rtl' : 'horizontal-ltr'),
        writingMode: wm,
        direction: dr === 'rtl' ? 'rtl' : 'ltr',
        isRtl: dr === 'rtl',
        isVertical: wm !== 'horizontal-tb'
      };
    }
    return S.axis;
  }

  function verticalController() {
    return (global.LexiCompat && global.LexiCompat.vertical) || global.LexiVerticalScroller || null;
  }

  function isVerticalScrollerActive() {
    return S.effectiveRenderer === 'LOGICAL_SCROLLER_X' && !!(S.axis && S.axis.isVertical);
  }

  function isRtlRoot() {
    return !!(S.axis && S.axis.isRtl && !S.axis.isVertical);
  }

  function activeStrip(visualW) {
    var W = Math.max(1, visualW || S.pageW || viewportW());
    var s = condenseScale();
    if (S.strip && S.strip.pageW === W && Math.abs(S.strip.condenseScale - s) < 1e-4) {
      return S.strip;
    }
    var stride = W / s;
    var isRtl = isRtlRoot();
    return {
      isRtl: isRtl,
      pageW: W,
      condenseScale: s,
      contentStride: stride,
      contentSpan: stride,
      screenSpan: W,
      total: Math.max(1, S.total || 1),
      originX: 0,
      stepSign: isRtl ? -1 : 1,
      negativeOverflow: false
    };
  }

  function computeStrip(bodySw, visualW, boxLeft, contentMinLeft) {
    var W = Math.max(1, visualW || S.pageW || viewportW());
    var s = condenseScale();
    var isRtl = isRtlRoot();
    if (global.LexiAxis && typeof global.LexiAxis.computeHorizontalStripMetrics === 'function') {
      return global.LexiAxis.computeHorizontalStripMetrics({
        pageW: W,
        condenseScale: s,
        bodyScrollWidth: bodySw,
        boxLeft: boxLeft,
        contentMinLeft: contentMinLeft,
        isRtl: isRtl
      });
    }
    var stride = W / s;
    var contentSpan = Math.max(bodySw || 0, stride);
    var screenSpan = contentSpan * s;
    var total = Math.max(1, Math.ceil((screenSpan - 2) / W));
    var negativeOverflow = isRtl && isFinite(contentMinLeft) && contentMinLeft < boxLeft - 2;
    var originX = !isRtl
      ? boxLeft
      : (negativeOverflow ? boxLeft : boxLeft + contentSpan - stride);
    return {
      isRtl: isRtl,
      pageW: W,
      condenseScale: s,
      contentStride: stride,
      contentSpan: contentSpan,
      screenSpan: screenSpan,
      total: total,
      originX: originX,
      stepSign: isRtl ? -1 : 1,
      negativeOverflow: negativeOverflow
    };
  }

  function currentTranslateX(strip, logicalPage) {
    var st = strip || activeStrip(S.pageW);
    if (global.LexiAxis && typeof global.LexiAxis.pageTranslateX === 'function') {
      return global.LexiAxis.pageTranslateX(st, logicalPage);
    }
    var contentOrigin = st.originX + st.stepSign * logicalPage * st.contentStride;
    return Math.round(contentOrigin * st.condenseScale);
  }

  function logicalPageFromScreenRect(rect, transformT, transformS, strip) {
    if (!rect || !strip) return 0;
    var s = (isFinite(transformS) && transformS > 0) ? transformS : strip.condenseScale;
    if (global.LexiAxis && typeof global.LexiAxis.logicalPageForRect === 'function' && Math.abs(s - strip.condenseScale) < 1e-6) {
      return global.LexiAxis.logicalPageForRect(rect, transformT, strip);
    }
    var stride = Math.max(1e-6, strip.contentStride);
    var tol = 4 / s;
    var raw;
    if (!strip.isRtl) {
      var contentLeft = (rect.left + transformT) / s;
      raw = Math.floor((contentLeft - strip.originX + tol) / stride);
    } else {
      var contentRight = (rect.right + transformT) / s;
      raw = Math.floor(((strip.originX + stride) - contentRight + tol) / stride);
    }
    return clamp(raw, 0, Math.max(0, strip.total - 1));
  }

  function logicalBandFromScreenRect(rect, transformT, strip) {
    if (!rect || !strip) return null;
    if (global.LexiAxis && typeof global.LexiAxis.logicalBandForRect === 'function') {
      return global.LexiAxis.logicalBandForRect(rect, transformT, strip);
    }
    var s = strip.condenseScale;
    var contentLeft = (rect.left + transformT) / s;
    var contentRight = (rect.right + transformT) / s;
    if (!strip.isRtl) {
      return { left: (contentLeft - strip.originX) * s, right: (contentRight - strip.originX) * s };
    }
    var logicalStart = strip.originX + strip.contentStride;
    return { left: (logicalStart - contentRight) * s, right: (logicalStart - contentLeft) * s };
  }

  function restingTransform(pageIdx, visualW) {
    var s = condenseScale();
    var st = activeStrip(visualW);
    var x = !st.isRtl && st.originX === 0
      ? -Math.round(pageIdx * visualW)
      : -currentTranslateX(st, pageIdx);
    return s === 1
      ? 'translate3d(' + x + 'px, 0, 0)'
      : 'translate3d(' + x + 'px, 0, 0) scaleX(' + s + ')';
  }

  function pageStep() {
    // Always use the exact visual viewport width as the column/page stride so CSS
    // subpixel rounding of (columnWidth + columnGap) can never drift columns off-grid
    // or feed back into body.width across repeated turns (D2).
    return viewportW();
  }

  function bridge() {
    return global.LexiBridge || null;
  }

  function callBridge(name) {
    try {
      var b2 = bridge();
      if (!b2 || typeof b2[name] !== 'function') return;
      if (arguments.length <= 1) {
        b2[name]();
      } else if (arguments.length === 2) {
        b2[name](arguments[1]);
      } else if (arguments.length === 3) {
        b2[name](arguments[1], arguments[2]);
      } else {
        b2[name].apply(b2, Array.prototype.slice.call(arguments, 1));
      }
    } catch (e) { /* bridge is optional */ }
  }

  /* ====================================================================== */
  /* 4. ENCAPSULATED PAGED & STAGE STYLES                                   */
  /* ====================================================================== */

  var STYLE_ID = 'paged-engine-style';

  /**
   * Encapsulates ALL pagination CSS and stage rules strictly inside paged-engine.js.
   * Disables native horizontal scrolling (`html { overflow-x: hidden !important }`)
   * and lays out <body> as multi-column pages translated inside the clipped viewport.
   *
   * IMPORTANT (Chromium Renderer Crash Guard):
   * Do NOT put `will-change: transform` on `body` or `.lexi-clone`! A multi-column `<body>`
   * can have a scrollWidth of 10,000px to 40,000px. Promoting it to its own GPU backing
   * texture exceeds Android WebView's max texture dimension and crashes the renderer process.
   */
  // Pagination owns the *outer* body frame, not publisher typography.
  // Class selectors such as body.titlepage/body.toc with !important padding
  // outrank html>body. A zero horizontal padding then makes the browser lay
  // out columns wider than the viewport stride; the error grows each turn.
  // Lock the same geometry on the live body, animation copies and probes.
  function applyColumnFrame(el, g, live) {
    if (!el || !el.style || !el.style.setProperty) return;
    var frame = {
      'width':fmtPx(g.layoutWidth) + 'px',
      'height':'calc(100vh - ' + (g.top + g.bottom) + 'px)',
      'box-sizing':'border-box',
      'margin-top':g.top + 'px', 'margin-right':'0px',
      'margin-bottom':g.bottom + 'px', 'margin-left':'0px',
      'padding-top':'0px', 'padding-right':fmtPx(g.layoutRight) + 'px',
      'padding-bottom':'0px', 'padding-left':fmtPx(g.layoutLeft) + 'px',
      'column-width':fmtPx(g.layoutColumnWidth) + 'px',
      'column-gap':fmtPx(g.layoutGap) + 'px',
      'column-count':'auto', 'column-fill':'auto'
    };
    if (live && (!S.liveFrame || S.liveFrame.el !== el)) {
      var original = {};
      Object.keys(frame).forEach(function(prop) {
        original[prop] = [el.style.getPropertyValue(prop),
          el.style.getPropertyPriority ? el.style.getPropertyPriority(prop) : ''];
      });
      S.liveFrame = {el:el, original:original};
    }
    Object.keys(frame).forEach(function(prop) {
      el.style.setProperty(prop, frame[prop], 'important');
    });
  }

  function restoreColumnFrame() {
    var saved = S.liveFrame;
    S.liveFrame = null;
    if (!saved) return;
    Object.keys(saved.original).forEach(function(prop) {
      var pair = saved.original[prop];
      if (pair[0]) saved.el.style.setProperty(prop, pair[0], pair[1]);
      else saved.el.style.removeProperty(prop);
    });
  }

  // A clone is not the original publication document: IDs are removed,
  // the body sits below the animation stage, and live media can restart.
  // Classify once per document/layout generation, not inside drag frames.
  // Unknown/inaccessible rules and excessive candidates fail to a live strip,
  // never to guessed/synthetic pixels.
  var COMPAT_NODE_LIMIT = 128;
  var COMPAT_RULE_LIMIT = 1024;

  function readerGeneratedSheet(node) {
    var id = String(node && node.id || '');
    return id === STYLE_ID || id.indexOf('lexi-') === 0;
  }

  function sheetKey(head, base) {
    if (!head || !head.querySelectorAll) return null;
    var nodes = head.querySelectorAll('style,link[rel~="stylesheet"]');
    if (nodes.length > 32) return null;
    var key = [], bytes = 0;
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      if (readerGeneratedSheet(n)) continue;
      var attrs = ['media', 'type', 'title', 'rel', 'disabled'].map(function(a) { return n.getAttribute(a) || ''; });
      if (String(n.tagName).toUpperCase() === 'LINK') {
        try { attrs.push('link', new URL(n.getAttribute('href'), base).href); }
        catch (e) { return null; }
      } else {
        var css = n.textContent || '';
        attrs.push('style', css);
        if (/url\s*\(|@import/i.test(css)) {
          try { attrs.push(new URL('.', base).href); } catch (e) { return null; }
        }
      }
      // A stylesheet too large to compare is not evidence of parity.
      bytes += attrs.join('').length;
      if (bytes > 256 * 1024) return null;
      key.push(attrs);
    }
    return JSON.stringify(key);
  }

  function contextKey(doc) {
    var de = doc && doc.documentElement;
    var body = doc && doc.body;
    if (!de || !body) return null;
    return JSON.stringify([de.getAttribute('id') || '', de.getAttribute('class') || '',
      de.getAttribute('dir') || '', de.getAttribute('lang') || '', de.getAttribute('xml:lang') || '',
      de.getAttribute('style') || '', body.getAttribute('id') || '',
      body.getAttribute('dir') || '', body.getAttribute('lang') || '', body.getAttribute('xml:lang') || '',
      String(body.className || '').trim()]);
  }

  function captureSourceFrame() {
    var b = document.body;
    if (!b) return;
    S.sourceFrame = {
      style: b.getAttribute('style') || '',
      context: contextKey(document),
      sheets: sheetKey(document.head, document.baseURI || global.location.href)
    };
  }

  function assessPublisherRules() {
    var sheets = document.styleSheets || [];
    var risks = {live: false, neighbor: false};
    if (sheets.length > 64) return {live: true, neighbor: true};
    var budget = COMPAT_RULE_LIMIT;
    function affectsLive(selector) {
      // Avoid discarding the normal animation on ordinary chapters whose
      // shared publisher stylesheet defines unrelated special panels. A
      // pseudo-element's subject can still exist even though the pseudo
      // itself is not a selectable DOM node.
      if (!selector || /:(?:hover|active|focus|checked|target|has)\b/i.test(selector)) return true;
      try {
        var subject = selector.replace(/::[\w-]+(?:\([^)]*\))?/g, '').trim();
        return !subject || !!document.querySelector(subject);
      } catch (e) { return true; }
    }
    function inspect(rules) {
      if (!rules) return;
      for (var j = 0; j < rules.length; j++) {
        if (--budget < 0) { risks.live = risks.neighbor = true; return; }
        var r = rules[j];
        var selector = r.selectorText || '';
        var risk = /(?:^|[^\\])#[\w-]+|(?:html|:root)\s*[>+~]|(?:^|[,\s])body\s*:(?:first|last|only|nth|has|not|is|where)/i.test(selector);
        if (r.style) {
          var animation = r.style.getPropertyValue('animation-name');
          var position = r.style.getPropertyValue('position');
          var writing = r.style.getPropertyValue('writing-mode');
          risk = risk || (animation && animation !== 'none') || position === 'fixed' || position === 'sticky' ||
            (writing && writing !== 'horizontal-tb') || r.style.getPropertyValue('direction') === 'rtl';
          // The live geometry repair below handles an actually oversized
          // min-width. A neighbor's geometry is unmeasured, so don't clone it
          // when the publisher may impose such a minimum.
          var min = r.style.getPropertyValue('min-width');
          if (min && min !== '0px' && min !== '0' && min !== 'auto') risks.neighbor = true;
        }
        if (risk) {
          risks.neighbor = true;
          if (affectsLive(selector)) risks.live = true;
        }
        if (risks.live && risks.neighbor) return;
        if (r.styleSheet) inspect(r.styleSheet.cssRules);
        if (r.cssRules) inspect(r.cssRules);
        if (risks.live && risks.neighbor) return;
      }
    }
    try {
      for (var i = 0; i < sheets.length; i++) {
        if (readerGeneratedSheet(sheets[i].ownerNode) &&
            String(sheets[i].ownerNode.id) !== 'lexi-user-css') continue;
        inspect(sheets[i].cssRules);
        if (risks.live && risks.neighbor) break;
      }
    } catch (e) { risks.live = risks.neighbor = true; }
    return risks;
  }

  // Undo only the exact property we own; leave text, publisher markup, IDs,
  // links and all unrelated inline declarations untouched. A later layout
  // (including a wider viewport) re-evaluates, and Flow sees original styles.
  function applyCompatibilityStyle(bucket, node, prop, value, priority) {
    if (!node || !node.style || typeof node.style.setProperty !== 'function') return;
    var pr = priority || '';
    bucket.push({
      node: node,
      prop: prop,
      value: node.style.getPropertyValue(prop),
      priority: node.style.getPropertyPriority(prop),
      appliedValue: value,
      appliedPriority: pr
    });
    node.style.setProperty(prop, value, pr);
  }

  function restoreStyleBucket(bucket) {
    for (var i = bucket.length - 1; i >= 0; i--) {
      var e = bucket[i];
      if (!e || !e.node || !e.node.style) continue;
      var prop = e.prop || 'min-width';
      var expectedVal = e.appliedValue != null ? e.appliedValue : '0px';
      var expectedPr = e.appliedPriority != null ? e.appliedPriority : 'important';
      if (e.node.style.getPropertyValue(prop) !== expectedVal ||
          e.node.style.getPropertyPriority(prop) !== expectedPr) continue;
      if (e.value) e.node.style.setProperty(prop, e.value, e.priority || '');
      else e.node.style.removeProperty(prop);
    }
  }

  function restoreCompatibilityEdits() {
    var edits = S.compatibilityEdits;
    S.compatibilityEdits = [];
    restoreStyleBucket(edits);
    var attrs = S.compatibilityAttrs;
    S.compatibilityAttrs = [];
    for (var i = attrs.length - 1; i >= 0; i--) {
      var a = attrs[i];
      if (a && a.node && a.node.getAttribute && a.node.getAttribute(a.name) === a.value) {
        a.node.removeAttribute(a.name);
      }
    }
    if (global.LexiCompat && typeof global.LexiCompat.restorePagedFragmentation === 'function') {
      global.LexiCompat.restorePagedFragmentation();
    }
    S.fragmentedCount = 0;
    S.compatibilityTableCount = 0;
  }

  function wideFragment(node, width) {
    var rects = sentenceRects(node);
    for (var i = 0; i < rects.length; i++) {
      if (rects[i].right - rects[i].left > width + 4 &&
          rects[i].bottom > rects[i].top) return true;
    }
    return false;
  }

  // A fixed minimum width larger than the available column wins over
  // max-width:100% in CSS. Correct only a measured, oversized fragment
  // with that specific cause, then re-measure. Do not globally change
  // flex/grid/table/RTL, resize text, or clip unresolved content.
  function repairMeasuredMinWidths(root, geometry) {
    if (!root || !root.querySelectorAll) return false;
    var nodes = root.querySelectorAll('div,section,article,aside,figure,table,pre,img,video,svg,p,blockquote,ul,ol');
    // Do not measure every paragraph in a giant chapter. Prefer an explicit
    // inline minimum in that case; rule-based repairs are bounded separately.
    if (nodes.length > COMPAT_NODE_LIMIT)
      nodes = root.querySelectorAll('[style*="min-width"]');
    if (nodes.length > COMPAT_NODE_LIMIT) return true;
    var unresolved = false;
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i];
      var css = global.getComputedStyle(node);
      if (!/^\d+(?:\.\d+)?px$/.test(css.minWidth || '')) continue;
      var minWidth = parseFloat(css.minWidth);
      if (!isFinite(minWidth) || minWidth <= geometry.layoutColumnWidth + 4 / geometry.condenseScale) continue;
      if (!wideFragment(node, geometry.columnWidth)) continue;
      var edit = {node: node, prop: 'min-width',
        value: node.style.getPropertyValue('min-width'),
        priority: node.style.getPropertyPriority('min-width'),
        appliedValue: '0px', appliedPriority: 'important'};
      node.style.setProperty('min-width', '0px', 'important');
      if (wideFragment(node, geometry.columnWidth) ||
          (node.clientWidth > 0 && node.scrollWidth > node.clientWidth + 4)) {
        // No demonstrated repair; don't leave a speculative override behind.
        if (edit.value) node.style.setProperty('min-width', edit.value, edit.priority);
        else node.style.removeProperty('min-width');
        unresolved = true;
      } else {
        S.compatibilityEdits.push(edit);
      }
    }
    return unresolved;
  }

  var COMPAT_TABLE_LIMIT = 60;
  var COMPAT_CELL_LIMIT = 360;
  var MIN_READABLE_TABLE_CELL_PX = 36;
  var TABLE_HSCROLL_ATTR = 'data-lexi-hscroll';

  function parsePxValue(v) {
    var n = parseFloat(v);
    return isFinite(n) && n > 0 ? n : 0;
  }

  function horizPadBorderPx(el) {
    if (!el || !global.getComputedStyle) return 0;
    try {
      var cs = global.getComputedStyle(el);
      if (!cs) return 0;
      return parsePxValue(cs.paddingLeft) + parsePxValue(cs.paddingRight) +
        parsePxValue(cs.borderLeftWidth) + parsePxValue(cs.borderRightWidth);
    } catch (e) {
      return 0;
    }
  }

  function availableTableScreenWidth(table, geometry, scale) {
    var colW = geometry && geometry.columnWidth > 0 ? geometry.columnWidth : 0;
    var best = colW;
    var p = table && table.parentElement;
    if (p && p.getBoundingClientRect) {
      try {
        var pr = p.getBoundingClientRect();
        if (pr && pr.width > 0) {
          var inner = pr.width - horizPadBorderPx(p) * scale;
          if (inner > 0) best = best > 0 ? Math.min(best, inner) : inner;
        }
      } catch (e) {}
    }
    return best;
  }

  function ownTableElements(table, selector, limit) {
    var all = table.querySelectorAll ? table.querySelectorAll(selector) : [];
    var out = [];
    var max = Math.min(all.length, limit);
    for (var i = 0; i < max; i++) {
      var el = all[i];
      if (el.closest) {
        var owner = el.closest('table');
        if (owner && owner !== table) continue;
      }
      out.push(el);
    }
    return out;
  }

  function tableBoxOverflows(table, availScreenW, scale, checkScrollWidth) {
    if (!(availScreenW > 0)) return false;
    var r = null;
    try {
      r = table.getBoundingClientRect ? table.getBoundingClientRect() : null;
    } catch (e) {}
    if (r && r.width > availScreenW + 2) return true;
    if (checkScrollWidth) {
      var sw = table.scrollWidth || 0;
      if (sw > 0 && sw * scale > availScreenW + 2) return true;
      if (r && r.width > 0 && r.left !== undefined && r.right !== undefined) {
        var maxRight = r.left + availScreenW + 2;
        var minLeft = r.left - 2;
        var descendants = ownTableElements(table, 'th,td,img,svg,video', COMPAT_CELL_LIMIT);
        for (var i = 0; i < descendants.length; i++) {
          var d = descendants[i];
          var dr = null;
          try { dr = d.getBoundingClientRect ? d.getBoundingClientRect() : null; } catch (e) {}
          if (dr && dr.right > dr.left && dr.bottom > dr.top) {
            if (dr.right > maxRight || dr.left < minLeft) return true;
          }
        }
      }
    }
    return false;
  }

  function tableCellsStayReadablePaged(table, scale) {
    var cells = ownTableElements(table, 'th, td', COMPAT_CELL_LIMIT);
    for (var i = 0; i < cells.length; i++) {
      var cell = cells[i];
      var txt = String(cell.textContent || '').trim();
      if (txt.length < 4) continue;
      var r = null;
      try { r = cell.getBoundingClientRect ? cell.getBoundingClientRect() : null; } catch (e) {}
      if (!r || !(r.height > 0 && r.width > 0)) continue;
      if (r.width < MIN_READABLE_TABLE_CELL_PX) return false;
      var pb = horizPadBorderPx(cell) * scale;
      if (pb > 0 && r.width - pb < 20) return false;
    }
    return true;
  }

  function hasAncestorIn(node, list) {
    if (!list.length) return false;
    var p = node && node.parentElement;
    while (p) {
      if (list.indexOf(p) !== -1) return true;
      p = p.parentElement;
    }
    return false;
  }

  // Keep authored table-layout intact (auto or fixed) so tables that fit
  // naturally — such as auto-layout cards with a narrow percentage image cell
  // holding a fixed-em illustration — receive zero overrides. Only genuinely
  // overflowing tables get a reversible wrap-first trial, falling back to
  // reversible local horizontal scrolling when wrapping crushes cells.
  function repairMeasuredOverflowTables(root, geometry) {
    var res = { wrapped: 0, scrolled: 0, unresolved: false };
    if (!root || !root.querySelectorAll) return res;
    var tables = root.querySelectorAll('table');
    if (!tables || !tables.length) return res;
    var scale = (geometry && geometry.condenseScale > 0) ? geometry.condenseScale : 1;
    var limit = Math.min(tables.length, COMPAT_TABLE_LIMIT);
    var repaired = [];
    for (var i = 0; i < limit; i++) {
      var table = tables[i];
      if (!table || hasAncestorIn(table, repaired)) continue;
      if (table.hasAttribute && table.hasAttribute(TABLE_HSCROLL_ATTR)) continue;
      var availW = availableTableScreenWidth(table, geometry, scale);
      if (!tableBoxOverflows(table, availW, scale, true)) continue;

      // Step 1: reversible safe wrapping without altering table-layout or image sizes.
      var wrapEdits = [];
      applyCompatibilityStyle(wrapEdits, table, 'max-width', '100%', 'important');
      applyCompatibilityStyle(wrapEdits, table, 'width', '100%', 'important');
      var cells = ownTableElements(table, 'th, td', COMPAT_CELL_LIMIT);
      for (var c = 0; c < cells.length; c++) {
        applyCompatibilityStyle(wrapEdits, cells[c], 'overflow-wrap', 'anywhere', 'important');
        applyCompatibilityStyle(wrapEdits, cells[c], 'word-break', 'break-word', 'important');
      }
      if (!tableBoxOverflows(table, availW, scale, true) && tableCellsStayReadablePaged(table, scale)) {
        for (var w = 0; w < wrapEdits.length; w++) S.compatibilityEdits.push(wrapEdits[w]);
        repaired.push(table);
        res.wrapped++;
        continue;
      }

      // Step 2: revert ineffective or squeezing wrap edits and apply local horizontal scroll.
      restoreStyleBucket(wrapEdits);
      var scrollEdits = [];
      applyCompatibilityStyle(scrollEdits, table, 'display', 'block', 'important');
      applyCompatibilityStyle(scrollEdits, table, 'overflow-x', 'auto', 'important');
      applyCompatibilityStyle(scrollEdits, table, 'overflow-y', 'hidden', 'important');
      applyCompatibilityStyle(scrollEdits, table, 'max-width', '100%', 'important');
      applyCompatibilityStyle(scrollEdits, table, '-webkit-overflow-scrolling', 'touch', 'important');
      applyCompatibilityStyle(scrollEdits, table, 'touch-action', 'pan-x pan-y', 'important');
      if (table.setAttribute && (!table.hasAttribute || !table.hasAttribute(TABLE_HSCROLL_ATTR))) {
        table.setAttribute(TABLE_HSCROLL_ATTR, '1');
        S.compatibilityAttrs.push({ node: table, name: TABLE_HSCROLL_ATTR, value: '1' });
      }
      for (var s = 0; s < scrollEdits.length; s++) S.compatibilityEdits.push(scrollEdits[s]);
      repaired.push(table);
      res.scrolled++;
      if (tableBoxOverflows(table, availW, scale, false)) {
        res.unresolved = true;
      }
    }
    return res;
  }

  function assessCompatibility(geometry) {
    var reasons = [];
    var body = document.body;
    if (!body) return;
    var rules = assessPublisherRules();
    if (rules.live) reasons.push('publisher-rules');
    // Non-horizontal/RTL body geometry cannot be assumed to follow our
    // LTR clone strip. Keep cloneSafe=false so turns use the real live strip.
    if (global.LexiAxis && typeof global.LexiAxis.detectDocumentAxis === 'function') {
      S.axis = global.LexiAxis.detectDocumentAxis(document);
    } else {
      var bodyCss = global.getComputedStyle(body);
      var wm = (bodyCss.writingMode || 'horizontal-tb').toLowerCase();
      var dr = (bodyCss.direction || 'ltr').toLowerCase();
      S.axis = {
        axis: wm !== 'horizontal-tb' ? wm : (dr === 'rtl' ? 'horizontal-rtl' : 'horizontal-ltr'),
        writingMode: wm,
        direction: dr === 'rtl' ? 'rtl' : 'ltr',
        isRtl: dr === 'rtl',
        isVertical: wm !== 'horizontal-tb'
      };
    }
    var unsupportedAxis = S.axis.isVertical || S.axis.isRtl;
    if (unsupportedAxis) reasons.push('writing-axis');

    var unresolved = !unsupportedAxis && repairMeasuredMinWidths(body, geometry);
    var minWidthCount = S.compatibilityEdits.length;
    if (minWidthCount) reasons.push('measured-width');

    var tableRepair = !unsupportedAxis
      ? repairMeasuredOverflowTables(body, geometry)
      : { wrapped: 0, scrolled: 0, unresolved: false };
    S.compatibilityTableCount = tableRepair.wrapped + tableRepair.scrolled;
    if (S.compatibilityTableCount > 0) reasons.push('measured-table');
    if (tableRepair.unresolved) unresolved = true;
    if (unresolved) reasons.push('unresolved-width');

    var fragCount = 0;
    if (!unsupportedAxis && global.LexiCompat && typeof global.LexiCompat.repairPagedFragmentation === 'function') {
      var availH = (body.clientHeight && body.clientHeight > 0)
        ? body.clientHeight
        : Math.max(1, viewportH() - geometry.top - geometry.bottom);
      var fragResult = global.LexiCompat.repairPagedFragmentation(body, {
        availH: availH,
        pageW: S.pageW || geometry.pageWidth,
        colStep: geometry.pageWidth / Math.max(1, geometry.columns),
        currentPage: S.index || 0
      });
      fragCount = fragResult && fragResult.fragmented ? fragResult.fragmented : 0;
      if (fragCount > 0) reasons.push('fragmentable-block');
    }
    S.fragmentedCount = fragCount;

    // Preserve the live surface for moving, stateful, internally painted,
    // intrinsic-size, or interactive objects. No copies of SVG fragment IDs.
    var inlineRisk = body.querySelectorAll('[style*="animation"],[style*="position"],[style*="writing-mode"]');
    if (inlineRisk.length) reasons.push('inline-motion');
    // Never create duplicate active WebViews/media/control instances even
    // when the stateful element happens to be off the current page.
    if (body.querySelector('canvas,video,audio,iframe,object,embed,input,select,textarea,details,[contenteditable]'))
      reasons.push('stateful-content');
    var dynamic = body.querySelectorAll('marquee,canvas,video,audio,iframe,object,embed,svg,math,picture,img,input,select,textarea,details,[contenteditable]');
    if (dynamic.length > COMPAT_NODE_LIMIT) reasons.push('complex-content');
    S.compatibilityMedia = dynamic.length <= COMPAT_NODE_LIMIT ? Array.prototype.slice.call(dynamic) : [];
    S.compatibility = {cloneSafe: reasons.length === 0, reasons: reasons,
      corrections: minWidthCount + S.compatibilityTableCount + fragCount,
      tablesWrapped: tableRepair.wrapped, tablesScrolled: tableRepair.scrolled,
      unresolved: unresolved || !!unsupportedAxis,
      neighborSafe: !rules.neighbor, bands: []};
    S.layoutRevision++;
  }

  function updateCompatibilityBands() {
    var strip = activeStrip(S.pageW);
    var tX = currentTranslateX(strip, S.index);
    S.compatibility.bands = S.compatibilityMedia.map(function(el) {
      var r = el.getBoundingClientRect();
      if (!(r.right > r.left && r.bottom > r.top)) return null;
      return logicalBandFromScreenRect(r, tX, strip);
    }).filter(function(r) { return r !== null; });
  }

  function liveStripNeeded(target) {
    if (target.targetKind !== 'same-chapter') return false;
    var c = S.compatibility;
    if (!c.cloneSafe) return true;
    var a = Math.min(S.index, target.targetPageIndex) * S.pageW;
    var b = (Math.max(S.index, target.targetPageIndex) + 1) * S.pageW;
    return c.bands.some(function(r) { return r.left < b && r.right > a; });
  }

  function realBoundaryNeeded(target) {
    if (target.targetKind === 'same-chapter') return false;
    var kind = target.targetKind === 'prev-chapter' ? 'prev' : 'next';
    var n = S.neighbors[kind];
    // A missing preview must never reveal the current chapter again. The
    // pending true document will be positioned behind the outgoing surface.
    return !n || !n.cloneSafe || !S.compatibility.cloneSafe || !S.compatibility.neighborSafe ||
      S.compatibility.bands.some(function(r) {
        return r.left < (S.index + 1) * S.pageW && r.right > S.index * S.pageW;
      }) || (kind === 'prev' && S.neighborLayoutDirty);
  }

  function neighborCloneSafe(html, baseUrl) {
    // Need positively matching publisher styles/context, not just a copied
    // body. No DOM/animations are mounted from this parse.
    if (!S.sourceFrame || !global.DOMParser) return false;
    try {
      var parsed = new global.DOMParser().parseFromString(html, 'text/html');
      if (!parsed.body || (parsed.body.getAttribute('style') || '') !== S.sourceFrame.style) return false;
      if (parsed.body.querySelector('img,svg,picture,video,audio,canvas,object,iframe,embed,math,marquee,input,select,textarea,details,table,style,link[rel~="stylesheet"],[style*="animation"],[style*="position"],[style*="min-width"],[style*="writing-mode"]')) return false;
      var key = sheetKey(parsed.head, baseUrl);
      return key !== null && key === S.sourceFrame.sheets &&
        contextKey(parsed) === S.sourceFrame.context;
    } catch (e) { return false; }
  }

  function applyModeStyles() {
    var parent = document.head || document.documentElement;
    var el = document.getElementById(STYLE_ID);
    var g = layoutGeometry(viewportW(), (document.documentElement && document.documentElement.clientHeight) || global.innerHeight || 1, CFG);
    detectCurrentAxis();
    if (S.enabled && S.axis && S.axis.isVertical) {
      S.effectiveRenderer = 'LOGICAL_SCROLLER_X';
      if (S.raf) {
        global.cancelAnimationFrame(S.raf);
        S.raf = null;
      }
      S.turn = null;
      S.holdingChapter = false;
      S.stageStale = true;
      destroyStage();
      restoreCompatibilityEdits();
      restoreColumnFrame();
      if (el && el.textContent !== '') el.textContent = '';
      if (document.body) {
        document.body.style.removeProperty('transform');
      }
      var vc = verticalController();
      if (vc && typeof vc.activate === 'function') {
        vc.activate(S.axis, {
          isPaged: true,
          marginTopPx: g.top,
          marginBottomPx: g.bottom,
          marginLeftPx: g.left,
          marginRightPx: g.right
        });
      }
      return;
    }
    var prevVc = verticalController();
    if (prevVc && typeof prevVc.isActive === 'function' && prevVc.isActive()) {
      prevVc.deactivate();
    }
    S.effectiveRenderer = 'HORIZONTAL_PAGED';
    if (!el) {
      el = document.createElement('style');
      el.id = STYLE_ID;
    }
    global.__lexiPagedMarginLeftPx = g.left;
    global.__lexiPagedMarginRightPx = g.right;
    var isScaled = Math.abs(g.condenseScale - 1) > 1e-4;
    var gap = g.gap;
    var columnVw = g.columns === 2 ? '50vw' : '100vw';
    var vertical = g.top + g.bottom;
    var margin = g.top + 'px 0 ' + g.bottom + 'px 0';
    var bodyWidthCss = isScaled ? fmtPx(g.layoutWidth) + 'px' : '100vw';
    var pad = isScaled
      ? '0 ' + fmtPx(g.layoutRight) + 'px 0 ' + fmtPx(g.layoutLeft) + 'px'
      : '0 ' + g.right + 'px 0 ' + g.left + 'px';
    var colWidthCss = isScaled
      ? fmtPx(g.layoutColumnWidth) + 'px'
      : 'calc(' + columnVw + ' - ' + gap + 'px)';
    var colGapCss = isScaled ? fmtPx(g.layoutGap) + 'px' : gap + 'px';
    var mediaCounterCss = '';
    if (isScaled) {
      var invStr = Math.round((1 / g.condenseScale) * 10000) / 10000;
      var mediaMaxW = g.condenseScale < 1 ? (Math.round(g.condenseScale * 10000) / 100) + '%' : '100%';
      mediaCounterCss =
        'img,svg,video{max-width:' + mediaMaxW + '!important;}' +
        'body img,body video,body svg,.lexi-clone img,.lexi-clone video,.lexi-clone svg{' +
        'transform:scaleX(' + invStr + ')!important;transform-origin:center center!important;}' +
        'body svg svg,.lexi-clone svg svg{max-width:100%!important;transform:none!important;}';
    }
    var modeCss = S.enabled
      ? 'html{position:relative!important;overflow:hidden!important;overflow-x:hidden!important;overflow-y:hidden!important;' +
        'touch-action:none!important;height:100%!important;width:100vw!important;margin:0!important;padding:0!important;' +
        'scrollbar-width:none!important;box-sizing:border-box!important;}' +
        'html::-webkit-scrollbar{display:none!important;}' +
        'html,body{overscroll-behavior:none!important;}' +
        'html>body{position:absolute!important;left:0!important;top:0!important;' +
        'width:' + bodyWidthCss + '!important;height:calc(100vh - ' + vertical + 'px)!important;margin:' + margin + '!important;' +
        'padding:' + pad + '!important;box-sizing:border-box!important;' +
        'overflow:visible!important;overflow-x:visible!important;overflow-y:visible!important;' +
        'touch-action:none!important;-ms-touch-action:none!important;' +
        'column-width:' + colWidthCss + '!important;' +
        '-webkit-column-width:' + colWidthCss + '!important;' +
        'column-gap:' + colGapCss + '!important;-webkit-column-gap:' + colGapCss + '!important;' +
        'column-fill:auto!important;-webkit-column-fill:auto!important;' +
        'transform-origin:0 0!important;' +
        'word-wrap:break-word!important;overflow-wrap:break-word!important;}' +
        // Identical selectors for the live body, stage copies AND offstage
        // measurement bodies. The old lists omitted clone divs and headings
        // from max-width, making decorated panels jump at the reveal swap.
        'html body a:not([data-lexi-number-link]),html body li,html body p,html body blockquote,html body div,html body span,' +
        'html body h1,html body h2,html body h3,html body h4,html body h5,html body h6,' +
        'html body td,html body th,html body code,html body pre{' +
        'overflow-wrap:anywhere!important;word-break:break-word!important;box-sizing:border-box!important;}' +
        'html body a:not([data-lexi-number-link]),html body li,html body p,html body blockquote,html body div,' +
        'html body ol,html body ul,html body table,html body pre,' +
        'html body h1,html body h2,html body h3,html body h4,html body h5,html body h6{' +
        'max-width:100%!important;box-sizing:border-box!important;}' +
        // A publisher's numeric chip width may be content-box and its padding
        // almost as wide as the number. Preserve its box model and keep the
        // complete number together; other prose/links still wrap safely.
        'html body a[data-lexi-number-link]{white-space:nowrap!important;overflow-wrap:normal!important;word-break:normal!important;}' +
        'html body table th,.lexi-clone table th{overflow-wrap:break-word!important;word-break:normal!important;}' +
        'html body pre{white-space:pre-wrap!important;}' +
        'figure,img,svg,table,pre,h1,h2,h3,h4,h5,h6{break-inside:avoid-column;-webkit-column-break-inside:avoid;}' +
        'html body [data-lexi-fragmentable="1"],.lexi-clone [data-lexi-fragmentable="1"]{break-inside:auto!important;-webkit-column-break-inside:auto!important;page-break-inside:auto!important;}' +
        'html body table[data-lexi-fragmentable="1"] thead,.lexi-clone table[data-lexi-fragmentable="1"] thead{display:table-header-group;}' +
        'html body table[data-lexi-fragmentable="1"] caption,.lexi-clone table[data-lexi-fragmentable="1"] caption{break-after:avoid-column;-webkit-column-break-after:avoid;}' +
        'html body table[data-lexi-fragmentable="1"] tr:not([data-lexi-oversized-row="1"]),.lexi-clone table[data-lexi-fragmentable="1"] tr:not([data-lexi-oversized-row="1"]){break-inside:avoid-column;-webkit-column-break-inside:avoid;}' +
        'html body table[data-lexi-fragmentable="1"] tr[data-lexi-oversized-row="1"],.lexi-clone table[data-lexi-fragmentable="1"] tr[data-lexi-oversized-row="1"]{break-inside:auto!important;-webkit-column-break-inside:auto!important;}' +
        'p,li,blockquote{orphans:2;widows:2;}' +
        'img,svg,video,figure{max-width:100%!important;max-height:calc(100vh - ' + (vertical + 28) + 'px)!important;' +
        'height:auto!important;object-fit:contain!important;}' +
        mediaCounterCss +
        '#lexi-turn-stage{position:fixed;left:0;top:0;right:0;bottom:0;z-index:2147480000;' +
        'pointer-events:none;overflow:hidden;display:none;}' +
        '#lexi-turn-stage.lexi-on{display:block;}' +
        '#lexi-turn-stage .lexi-layer{position:absolute;left:0;top:0;right:0;bottom:0;overflow:hidden;}' +
        // The copies are temporary page surfaces, not a second live document.
        // Prevent publisher marquees/keyframes from animating all offscreen clones.
        '#lexi-turn-stage .lexi-clone,#lexi-turn-stage .lexi-clone *{' +
        'animation-play-state:paused!important;-webkit-animation-play-state:paused!important;}' +
        '#lexi-turn-stage .lexi-clone{position:absolute;left:0;top:0;' +
        'width:' + bodyWidthCss + '!important;height:calc(100vh - ' + vertical + 'px)!important;margin:' + margin + '!important;' +
        'padding:' + pad + '!important;box-sizing:border-box!important;' +
        'column-width:' + colWidthCss + '!important;' +
        '-webkit-column-width:' + colWidthCss + '!important;' +
        'column-gap:' + colGapCss + '!important;-webkit-column-gap:' + colGapCss + '!important;' +
        'column-fill:auto!important;-webkit-column-fill:auto!important;' +
        'transform-origin:0 0!important;' +
        'overflow:visible!important;overflow-x:visible!important;overflow-y:visible!important;}'
      : '';
    // Keep paged engine styles at the end of <head> so they always override
    // `html, body { overflow-x: hidden !important }` from #lexi-theme-style.
    if (el.textContent !== modeCss) el.textContent = modeCss;
    if (parent && (el.parentNode !== parent || parent.lastChild !== el)) parent.appendChild(el);
    if (S.enabled) applyColumnFrame(document.body, g, true);
    else {
      restoreCompatibilityEdits();
      restoreColumnFrame();
    }
  }

  /* ====================================================================== */
  /* 5. VIEWPORT-LOCKED MEASUREMENT & TRANSLATION                           */
  /* ====================================================================== */

  /**
   * Measures total pages from <body>'s multi-column layout without relying on
   * native horizontal scrollbars. Temporarily clears body transform if needed
   * so scrollWidth reflects the unshifted multi-column span accurately.
   */
  function measureTotal() {
    var W = Math.max(1, S.pageW);
    var body = document.body;
    var de = document.documentElement;
    if (!body) return 1;

    var prevTransform = body.style.getPropertyValue('transform');
    body.style.setProperty('overflow', 'visible', 'important');
    body.style.setProperty('overflow-x', 'visible', 'important');
    body.style.setProperty('overflow-y', 'visible', 'important');
    body.style.setProperty('transform', 'none', 'important');
    var s = condenseScale();
    var bodySw = body.scrollWidth || 0;
    // html>body is locked at position:absolute; left:0; top:0; inside html { margin:0; padding:0 }.
    // Using 0 for boxLeft avoids reading a stale pre-layout transform offset as the strip origin.
    var boxLeft = 0;
    var contentMinLeft = null;
    if (isRtlRoot() && body.firstElementChild && body.lastElementChild && body.getBoundingClientRect) {
      try {
        var rFirst = body.firstElementChild.getBoundingClientRect();
        var rLast = body.lastElementChild.getBoundingClientRect();
        if (rFirst && rLast && isFinite(rFirst.left) && isFinite(rLast.left)) {
          contentMinLeft = Math.min(rFirst.left, rLast.left);
        }
      } catch (e) {}
    }
    var swBase = s === 1
      ? Math.max(bodySw, de ? de.clientWidth : 0, W)
      : Math.max(bodySw, W / s);
    S.strip = computeStrip(swBase, W, boxLeft, contentMinLeft);
    if (prevTransform) {
      body.style.setProperty('transform', prevTransform, 'important');
    } else {
      body.style.removeProperty('transform');
    }
    return S.strip.total;
  }

  /**
   * Viewport-locked page positioning: translates <body> underneath the clipped
   * <html> viewport (`translate3d(-pageIndex * pageWidth, 0, 0)`) and pins
   * native scroll offsets to (0, 0) — never jumping via horizontal window.scrollTo.
   * Explicitly enforces `overflow: visible !important` on <body> so columns 2..N
   * are never clipped by base stylesheet rules (`html, body { overflow-x: hidden }`).
   */
  function jumpTo(page, notify) {
    if (isVerticalScrollerActive()) {
      var vc = verticalController();
      if (vc && typeof vc.goToPage === 'function') vc.goToPage(page, 'instant');
      if (notify) notifyPageState();
      return;
    }
    var W = S.pageW;
    try {
      if (document.documentElement) {
        document.documentElement.scrollLeft = 0;
        document.documentElement.scrollTop = 0;
      }
      if (document.body) {
        document.body.scrollLeft = 0;
        document.body.scrollTop = 0;
        document.body.style.setProperty('position', 'absolute', 'important');
        document.body.style.setProperty('left', '0', 'important');
        document.body.style.setProperty('top', '0', 'important');
        document.body.style.setProperty('width', layoutBodyWidth(W) + 'px', 'important');
        document.body.style.setProperty('overflow', 'visible', 'important');
        document.body.style.setProperty('overflow-x', 'visible', 'important');
        document.body.style.setProperty('overflow-y', 'visible', 'important');
        document.body.style.setProperty('transform-origin', '0 0', 'important');
        document.body.style.setProperty('transform', restingTransform(page, W), 'important');
      }
    } catch (e) {}
    if (notify) notifyPageState();
  }

  /**
   * Re-pins the native scroll offsets to (0, 0) and restores the resting page
   * transform.
   *
   * Paged mode is a translate3d step, never a scroll. Some WebViews still pan the
   * document on a vertical swipe, because their scrolling is the platform's own
   * and ignores `overflow:hidden`; the reader then sees the page slide up into
   * black space. Calling this on every vertical gesture, and on any stray scroll,
   * puts the page back under the viewport immediately.
   */
  function pinScroll() {
    if (isVerticalScrollerActive()) return;
    try {
      var se = document.scrollingElement || document.documentElement;
      if (se && (se.scrollTop || se.scrollLeft)) {
        se.scrollTop = 0;
        se.scrollLeft = 0;
      }
      if (document.documentElement &&
          (document.documentElement.scrollTop || document.documentElement.scrollLeft)) {
        document.documentElement.scrollTop = 0;
        document.documentElement.scrollLeft = 0;
      }
      if (document.body && (document.body.scrollTop || document.body.scrollLeft)) {
        document.body.scrollTop = 0;
        document.body.scrollLeft = 0;
      }
      if (global.scrollY || global.scrollX) {
        global.scrollTo(0, 0);
      }
      // Never fight a turn that is mid-flight; its own renderer owns the transform.
      if (!S.turn && S.pageW > 0 && document.body) {
        document.body.style.setProperty('transform', restingTransform(S.nativeStage ? S.nativeStage.page : S.index, S.pageW), 'important');
      }
    } catch (e) {}
  }

  // Internal positioning does not clear the saved ratio. Public goToPage
  // and committed gestures do, so an explicit jump always takes precedence.
  function moveToPage(idx, animate) {
    S.nativeStage = null;
    var target = clamp(Math.round(idx || 0), 0, S.total - 1);
    if (target === S.index) {
      jumpTo(target, false);
      notifyPageState();
      return API;
    }
    if (animate && Math.abs(target - S.index) === 1) {
      flip(target > S.index ? 1 : -1);
      return API;
    }
    S.index = target;
    jumpTo(target, false);
    notifyPageState();
    return API;
  }

  // A sentence may straddle columns: use its individual line rectangles,
  // not a union bounding box that starts on an earlier page.
  function visibleRect(rect) {
    return rect && rect.right > 0 && rect.left < viewportW() &&
      rect.bottom > 0 && rect.top < viewportH() &&
      rect.right > rect.left && rect.bottom > rect.top;
  }

  function nativeCaptureProof(includeBoxes) {
    var w = viewportW(), h = viewportH();
    var marker = document.head && document.head.querySelector('meta[name="lexi-chapter-load"]');
    var proof = { page: S.nativeStage ? S.nativeStage.page : S.index,
      revision: S.layoutRevision, sequence: S.nativeStage ? S.nativeStage.sequence : 0,
      token: marker ? marker.getAttribute('content') : '', width: w, height: h, positioned: true, boxes: [], textAnchors: [] };
    if (!document.body || !global.getComputedStyle || w <= 0 || h <= 0) return proof;
    if (!isVerticalScrollerActive()) {
      var actual = document.body.style.getPropertyValue('transform');
      var expected = restingTransform(proof.page, S.pageW);
      // CSSOM normalizes zero/spacing; compare the actual transformation matrix when available.
      try {
        if (global.DOMMatrixReadOnly) {
          var am = new global.DOMMatrixReadOnly(global.getComputedStyle(document.body).transform);
          var em = new global.DOMMatrixReadOnly(expected);
          proof.positioned = Math.abs(am.m41-em.m41) < 0.5 && Math.abs(am.m42-em.m42) < 0.5 &&
            Math.abs(am.m11-em.m11) < 0.005 && Math.abs(am.m22-em.m22) < 0.005;
        } else proof.positioned = actual.replace(/px|\s/g,'') === expected.replace(/px|\s/g,'');
      } catch (_) { proof.positioned = false; }
    }
    if (includeBoxes === false) return proof;
    function opaqueRgb(value) {
      var match = /^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([\d.]+))?\s*\)$/.exec(value || '');
      if (!match || (match[4] != null && +match[4] < 0.98)) return null;
      return [+match[1], +match[2], +match[3]];
    }
    function contrastingBackground(css) {
      var rgb = opaqueRgb(css.backgroundColor);
      if (rgb) return rgb;
      // A dark/light opaque gradient is also a background. Avoid heterogeneous
      // gradients/images since a paper-colored stop could legitimately match the page.
      var img = css.backgroundImage || '';
      if (!/^(?:repeating-)?(?:linear|radial)-gradient\(/.test(img) || /url\(/.test(img)) return null;
      var stops = img.match(/rgba?\([^)]*\)/g) || [];
      if (stops.length < 2) return null;
      var first = opaqueRgb(stops[0]);
      if (!first || stops.some(function(stop) {
        var color = opaqueRgb(stop);
        return !color || Math.max(Math.abs(color[0]-first[0]), Math.abs(color[1]-first[1]), Math.abs(color[2]-first[2])) > 65;
      })) return null;
      return first;
    }
    var nodes = document.body.querySelectorAll('div,section,aside,blockquote,pre,table,td,ul,ol,figure,[style]');
    // Only opaque backgrounds with adequate visible area are paint probes.
    // No layout mutation, text extraction, or forced white/black theme.
    for (var i = 0; i < Math.min(nodes.length, 3000) && proof.boxes.length < 12; i++) {
      var el = nodes[i];
      var rects = el.getClientRects ? el.getClientRects() : [el.getBoundingClientRect()];
      var css = null;
      for (var j = 0; j < rects.length && proof.boxes.length < 12; j++) {
        var r = rects[j];
        var left = Math.max(0, r.left), right = Math.min(w, r.right);
        var top = Math.max(0, r.top), bottom = Math.min(h, r.bottom);
        if (!(right-left >= 56 && bottom-top >= 24)) continue;
        css = css || global.getComputedStyle(el);
        var rgb = contrastingBackground(css);
        if (!rgb || css.visibility === 'hidden' ||
            css.display === 'none' || (css.opacity != null && css.opacity !== '' && +css.opacity < 0.98)) continue;
        // For a fragment spanning the viewport edge, only sample the visible part.
        var inset = Math.min(9, (right-left)*0.08);
        proof.boxes.push({l:(left+inset)/w, r:(right-inset)/w, t:(top+4)/h, b:(bottom-4)/h,
          rgb: (rgb[0] << 16) | (rgb[1] << 8) | rgb[2]});
      }
    }
    // Text-only pages previously had no pixel geometry evidence at all. For
    // ordinary left-to-right paragraphs, retain only normalized line-start
    // bounds and foreground color, never the text. Group text fragments on
    // the same line so inline sentence spans cannot create false left edges.
    // This is a bounded, conservative corroborating probe, not OCR.
    if (!isRtlRoot() && !isVerticalScrollerActive() && document.createRange && document.createTreeWalker) {
      var paras = document.body.querySelectorAll('p');
      var candidates = [];
      var processedNodes = 0;
      for (var pi = 0; pi < Math.min(paras.length, 3000) && candidates.length < 24 && processedNodes < 96; pi++) {
        var para = paras[pi];
        var pr = para.getClientRects ? para.getClientRects() : [];
        if (!Array.prototype.some.call(pr, visibleRect)) continue;
        var ps = global.getComputedStyle(para);
        if (ps.direction === 'rtl' || ps.visibility === 'hidden' ||
            ps.textAlign === 'right' || ps.textAlign === 'center') continue;
        var lines = [];
        var walker = document.createTreeWalker(para, 4 /* SHOW_TEXT */);
        var tn;
        while (processedNodes < 96 && (tn = walker.nextNode())) {
          processedNodes++;
          if (!tn.nodeValue || !tn.nodeValue.trim()) continue;
          var range = document.createRange();
          range.selectNodeContents(tn);
          var fragments = range.getClientRects();
          var ns = global.getComputedStyle(tn.parentElement || para);
          var ink = opaqueRgb(ns.color);
          for (var fi = 0; fi < fragments.length; fi++) {
            var fr = fragments[fi];
            if (!visibleRect(fr) || fr.left < 0 || fr.right > w + 0.5 ||
                fr.top < 0 || fr.bottom > h || fr.bottom - fr.top < 8) continue;
            var line = lines.find(function(a) {
              return Math.abs(a.top - fr.top) < 3 && Math.abs(a.bottom - fr.bottom) < 3;
            });
            if (!line) {
              line = {left: fr.left, right: fr.right, top: fr.top, bottom: fr.bottom, ink: ink};
              lines.push(line);
            } else {
              if (fr.left < line.left) { line.left = fr.left; line.ink = ink; }
              line.right = Math.max(line.right, fr.right);
            }
          }
        }
        lines.forEach(function(line) {
          if (line.ink && line.left >= 6 && line.left < w * 0.35 &&
              line.right - line.left >= w * 0.22) candidates.push(line);
        });
      }
      candidates.sort(function(a,b) { return a.top-b.top; });
      // Sample across the viewport, not just the first paragraph.
      var count = Math.min(8, candidates.length);
      for (var ai = 0; ai < count; ai++) {
        var line = candidates[Math.floor(ai * candidates.length / count)];
        proof.textAnchors.push({l:line.left/w, t:line.top/h, b:line.bottom/h,
          rgb:(line.ink[0]<<16)|(line.ink[1]<<8)|line.ink[2]});
      }
    }
    return proof;
  }

  function sentenceRects(el) {
    return el.getClientRects ? el.getClientRects() : [el.getBoundingClientRect()];
  }

  function visibleSentenceIndex() {
    var nodes = document.body ? document.body.querySelectorAll('.lexi-s[data-idx]') : [];
    var lastBefore = -1, firstAfter = -1;
    var rtl = isRtlRoot();
    for (var i = 0; i < nodes.length; i++) {
      var idx = parseInt(nodes[i].getAttribute('data-idx'), 10);
      if (!isFinite(idx) || idx < 0) continue;
      var rects = sentenceRects(nodes[i]);
      for (var j = 0; j < rects.length; j++) {
        var rect = rects[j];
        if (visibleRect(rect)) return idx;
        if (rect.right > rect.left) {
          var isBefore = rtl ? rect.left >= viewportW() : rect.right <= 0;
          var isAfter = rtl ? rect.right <= 0 : rect.left >= viewportW();
          if (isBefore) lastBefore = idx;
          if (isAfter && firstAfter < 0) firstAfter = idx;
        }
      }
    }
    // An ornamental final page can have no speech. Prefer the next readable
    // sentence if there is one; at chapter end use the last real sentence.
    return firstAfter >= 0 ? firstAfter : lastBefore;
  }

  function userPageNavigation() {
    S.styleAnchor = null;
    // Suppress locally before the asynchronous Kotlin callback, so a new
    // spoken sentence cannot undo a swipe that is already underway.
    S.speechFollowSuppressed = true;
    callBridge('onUserPageNavigation');
  }

  function findVisibleAnchor() {
    if (!S.enabled || !document.body) return null;
      var rtl = isRtlRoot();
      var nodes = document.body.querySelectorAll('.lexi-s[data-idx]');
      for (var i = 0; i < nodes.length; i++) {
        var rects = sentenceRects(nodes[i]);
        for (var j = 0; j < rects.length; j++) {
          var rect = rects[j];
          if (!visibleRect(rect)) continue;
          var range = null;
          // On WebViews with caretRangeFromPoint, preserve a real character
          // position at the logical start edge of the first visible line.
          try {
            if (document.caretRangeFromPoint) {
              var probeX = rtl ? rect.right - 2 : rect.left + 2;
              var x = Math.max(1, Math.min(viewportW() - 1, probeX));
              var y = Math.max(1, Math.min(viewportH() - 1, (rect.top + rect.bottom) / 2));
              var caret = document.caretRangeFromPoint(x, y);
              if (caret && nodes[i].contains(caret.startContainer)) {
                range = caret.cloneRange();
                if (range.startContainer.nodeType === 3 &&
                    range.startOffset < range.startContainer.length)
                  range.setEnd(range.startContainer, range.startOffset + 1);
              }
            }
          } catch (e) {}
          return { element: nodes[i], range: range, relativeLine: j / Math.max(1, rects.length) };
        }
      }
    return null;
  }

  function notifyPageState() {
    if (isVerticalScrollerActive()) {
      var vc = verticalController();
      if (vc && typeof vc.emitPosition === 'function') {
        var m = vc.emitPosition();
        if (m) {
          S.index = m.page;
          S.total = m.total;
          global.__lexiCurrentPage = S.index;
          global.__lexiTotalPages = S.total;
        }
      }
      return;
    }
    // Store a text fragment at the last committed page, before Android changes its viewport.
    S.viewportAnchor = findVisibleAnchor();
    global.__lexiCurrentPage = S.index;
    global.__lexiTotalPages = S.total;
    // Report the actual visible page separately from the saved destination.
    // A provisional reflow must never quantize the persisted chapter ratio.
    var b = bridge();
    if (b && typeof b.onPagedPositionChanged === 'function') {
      try {
        var marker = document.head && document.head.querySelector('meta[name="lexi-chapter-load"]');
        var token = marker ? marker.getAttribute('content') : '';
        b.onPagedPositionChanged(S.index, S.total, API.getSavedRatio(), visibleSentenceIndex(), token);
      } catch (e) {}
    } else {
      callBridge('onPageStateChanged', S.index, S.total);
    }
  }

  /* ====================================================================== */
  /* 6. THE STAGE — three <body> clones of the chapter, built once, reused  */
  /* ====================================================================== */

  /**
   * Prepares a real <body> clone so publisher rules (`body p { ... }`) and `em`
   * inheritance match with 0.00 px layout drift. Strips any resting `transform`
   * copied from the live <body> inline style so the clone is positioned solely
   * by placeClone().
   */
  function prepareClone(el) {
    el.style.setProperty('position', 'absolute', 'important');
    el.style.setProperty('left', '0', 'important');
    el.style.setProperty('top', '0', 'important');
    el.style.setProperty('width', layoutBodyWidth(S.pageW) + 'px', 'important');
    el.style.setProperty('overflow', 'visible', 'important');
    el.style.setProperty('overflow-x', 'visible', 'important');
    el.style.setProperty('overflow-y', 'visible', 'important');
    el.style.setProperty('transform-origin', '0 0', 'important');
    el.style.setProperty('transform', restingTransform(0, S.pageW), 'important');
    var inline = document.body ? document.body.getAttribute('style') : null;
    if (inline) {
      var probe = document.createElement('div');
      probe.style.cssText = inline;
      for (var i = 0; i < probe.style.length; i++) {
        var prop = probe.style[i];
        if (/^(position|left|top|width|overflow|transform|-webkit-transform)/.test(prop)) continue;
        el.style.setProperty(prop, probe.style.getPropertyValue(prop), 'important');
      }
    }
    applyColumnFrame(el, layoutGeometry(viewportW(), viewportH(), CFG), false);
  }

  function markNumericLinks(root) {
    if (global.LexiCompat && typeof global.LexiCompat.markNumericLinks === 'function') {
      return global.LexiCompat.markNumericLinks(root);
    }
    if (!root || !root.querySelectorAll) return;
    var links = root.querySelectorAll('a[href]');
    for (var i=0; i<links.length; i++) {
      var link = links[i];
      // Only short standalone numbers, not prose, dates or long numeric URLs.
      if (/^[0-9]{1,6}$/.test(String(link.textContent || '').trim())) {
        link.setAttribute('data-lexi-number-link', '');
      } else if (link.hasAttribute('data-lexi-number-link')) {
        link.removeAttribute('data-lexi-number-link');
      }
    }
  }

  function cloneClassName(publisherClass) {
    var original = String(publisherClass || '').trim();
    return original ? 'lexi-clone ' + original : 'lexi-clone';
  }

  function cloneChapterInto(target) {
    var src = document.body;
    if (!src) return;
    var kids = src.childNodes;
    for (var i = 0; i < kids.length; i++) {
      var n = kids[i];
      if (n.nodeType === 1) {
        var tag = n.tagName;
        if (tag === 'SCRIPT' || tag === 'NOSCRIPT' || tag === 'TEMPLATE') continue;
        if (n.id === 'lexi-turn-stage' || n.id === 'lexi-page-turn-shadow') continue;
      }
      target.appendChild(n.cloneNode(true));
    }
    stripIds(target);
  }

  function stripIds(root) {
    var all = root.querySelectorAll('[id]');
    for (var i = 0; i < all.length; i++) all[i].removeAttribute('id');
    root.removeAttribute('id');
  }

  function copyHighlightClasses(clone) {
    var live = document.querySelectorAll('.lexi-s.lexi-user-hl');
    if (!live.length) return;
    var cloneSpans = clone.querySelectorAll('.lexi-s');
    for (var i = 0; i < live.length; i++) {
      var idx = live[i].getAttribute('data-idx');
      var bg = live[i].style && live[i].style.backgroundColor;
      var annotation = live[i].getAttribute('data-lexi-annotation');
      var annotationColor = live[i].style && live[i].style.getPropertyValue('--lexi-user-annotation-color');
      for (var j = 0; j < cloneSpans.length; j++) {
        if (cloneSpans[j].getAttribute('data-idx') === idx) {
          cloneSpans[j].classList.add('lexi-user-hl');
          if (bg) cloneSpans[j].style.backgroundColor = bg;
          if (annotation) {
            cloneSpans[j].setAttribute('data-lexi-annotation', annotation);
            cloneSpans[j].style.setProperty('--lexi-user-annotation-color',annotationColor);
          }
        }
      }
    }
  }

  function makeClone(kind) {
    var el = document.createElement('body');
    // Preserve class-based typography/decorations of the source body.
    el.className = cloneClassName(document.body && document.body.className);
    el.setAttribute('data-lexi-clone', kind);
    prepareClone(el);
    cloneChapterInto(el);
    copyHighlightClasses(el);
    return el;
  }

  function makeNeighborClone(kind, neighborData) {
    if (!neighborData || !neighborData.bodyHtml) return null;
    var el = document.createElement('body');
    el.className = cloneClassName(neighborData.bodyClass);
    el.setAttribute('data-lexi-clone', 'neighbor-' + kind);
    prepareClone(el);
    el.innerHTML = neighborData.bodyHtml;
    if(global.lexiApplyPublisherFontsTo)global.lexiApplyPublisherFontsTo(el);
    stripIds(el);
    if (global.lexiApplyReadingAidsTo && global.__lexiReadingAids)
      global.lexiApplyReadingAidsTo(el, global.__lexiReadingAids.bionic, global.__lexiReadingAids.firstWord);
    el.style.display = 'none';
    return el;
  }

  function buildStage() {
    destroyStage();

    var stage = document.createElement('div');
    stage.id = 'lexi-turn-stage';
    stage.style.width = viewportW() + 'px';
    stage.style.height = viewportH() + 'px';

    var reveal = document.createElement('div');
    reveal.className = 'lexi-layer';
    reveal.setAttribute('data-lexi-layer', 'reveal');
    reveal.style.zIndex = '10';

    var shadow = document.createElement('div');
    shadow.setAttribute('data-lexi-layer', 'shadow');
    shadow.style.cssText =
      'position:absolute;top:0;bottom:0;width:46px;pointer-events:none;z-index:15;';

    var front = document.createElement('div');
    front.className = 'lexi-layer';
    front.setAttribute('data-lexi-layer', 'front');
    front.style.zIndex = '20';

    var flap = document.createElement('div');
    flap.className = 'lexi-layer';
    flap.setAttribute('data-lexi-layer', 'flap');
    flap.style.zIndex = '30';
    flap.style.display = 'none';

    var flapShade = document.createElement('div');
    flapShade.setAttribute('data-lexi-shade', 'flap');
    flapShade.style.cssText = 'position:absolute;top:0;bottom:0;pointer-events:none;';

    var cloneReveal = makeClone('reveal');
    var cloneFront = makeClone('front');

    reveal.appendChild(cloneReveal);
    front.appendChild(cloneFront);
    flap.appendChild(flapShade);

    stage.appendChild(reveal);
    stage.appendChild(shadow);
    stage.appendChild(front);
    stage.appendChild(flap);

    document.documentElement.appendChild(stage);

    S.stage = stage;
    S.layers = { reveal: reveal, shadow: shadow, front: front, flap: flap, flapShade: flapShade };
    S.clones = {
      reveal: cloneReveal,
      front: cloneFront,
      flap: null,
      neighborNext: null,
      neighborPrev: null
    };
    S.stageStale = false;
    // Fresh clones of the live chapter: give them the current word paint too.
    if (global.lexiRepaintWordHighlight) global.lexiRepaintWordHighlight();
    return stage;
  }

  function ensureFlapClone() {
    if (S.clones.flap) return S.clones.flap;
    var el = makeClone('flap');
    S.layers.flap.insertBefore(el, S.layers.flapShade);
    S.clones.flap = el;
    return el;
  }

  function ensureNeighborClone(kind) {
    if (!S.clones || !S.layers) return null;
    if (kind === 'next') {
      if (!S.clones.neighborNext && S.neighbors.next) {
        var nextEl = makeNeighborClone('next', S.neighbors.next);
        if (nextEl) {
          S.layers.reveal.appendChild(nextEl);
          if (global.lexiApplyTypographyAidsTo && global.__lexiTypographyConfig) {
            nextEl.style.display = 'block';
            global.lexiApplyTypographyAidsTo(nextEl, global.__lexiTypographyConfig);
            nextEl.style.display = 'none';
          }
          S.clones.neighborNext = nextEl;
        }
      }
      return S.clones.neighborNext;
    }
    if (kind === 'prev') {
      if (!S.clones.neighborPrev && S.neighbors.prev) {
        var prevEl = makeNeighborClone('prev', S.neighbors.prev);
        if (prevEl) {
          S.layers.reveal.appendChild(prevEl);
          if (global.lexiApplyTypographyAidsTo && global.__lexiTypographyConfig) {
            prevEl.style.display = 'block';
            global.lexiApplyTypographyAidsTo(prevEl, global.__lexiTypographyConfig);
            prevEl.style.display = 'none';
          }
          S.clones.neighborPrev = prevEl;
        }
      }
      return S.clones.neighborPrev;
    }
    return null;
  }

  function destroyStage() {
    if (S.stage && S.stage.parentNode) S.stage.parentNode.removeChild(S.stage);
    S.stage = null;
    S.layers = null;
    S.clones = null;
    S.stageStale = true;
  }

  /**
   * Positions one clone to show `pageIdx`.
   * When `mirror` is true (back-of-page curled flap), horizontally mirrors that single
   * page slice around the viewport width (`translate3d(pageW, 0, 0) scaleX(-1) translate3d(-pageIdx * pageW, 0, 0)`).
   */
  function placeClone(clone, pageIdx, mirror) {
    if (!clone) return;
    var W = S.pageW;
    var s = condenseScale();
    var x = -Math.round(pageIdx * W);
    clone.style.setProperty('transform-origin', '0 0', 'important');
    if (mirror) {
      if (s === 1) {
        clone.style.setProperty(
          'transform',
          'translate3d(' + W + 'px, 0, 0) scaleX(-1) translate3d(' + x + 'px, 0, 0)',
          'important'
        );
      } else {
        var layoutX = -(pageIdx * (W / s));
        clone.style.setProperty(
          'transform',
          'translate3d(' + W + 'px, 0, 0) scaleX(' + (-s) + ') translate3d(' + fmtPx(layoutX) + 'px, 0, 0)',
          'important'
        );
      }
    } else {
      clone.style.setProperty(
        'transform',
        s === 1
          ? 'translate3d(' + x + 'px, 0, 0)'
          : 'translate3d(' + x + 'px, 0, 0) scaleX(' + s + ')',
        'important'
      );
    }
  }

  /**
   * Selects which clone is visible in the revealed layer (`same-chapter`,
   * `next-chapter`, or `prev-chapter`) and positions it at `targetPageIndex`.
   */
  function activateRevealClone(turn) {
    var C = S.clones;
    if (!C) return;
    var activeClone = C.reveal;
    if (turn.targetKind === 'next-chapter') {
      var nextC = ensureNeighborClone('next');
      if (nextC) activeClone = nextC;
    } else if (turn.targetKind === 'prev-chapter') {
      var prevC = ensureNeighborClone('prev');
      if (prevC) activeClone = prevC;
    }

    if (C.reveal) C.reveal.style.display = (activeClone === C.reveal) ? 'block' : 'none';
    if (C.neighborNext) C.neighborNext.style.display = (activeClone === C.neighborNext) ? 'block' : 'none';
    if (C.neighborPrev) C.neighborPrev.style.display = (activeClone === C.neighborPrev) ? 'block' : 'none';

    placeClone(activeClone, turn.targetPageIndex, false);
  }

  function themeBg() {
    if (S.bg) return S.bg;
    try {
      var bodyBg = document.body ? global.getComputedStyle(document.body).backgroundColor : '';
      var htmlBg = document.documentElement ? global.getComputedStyle(document.documentElement).backgroundColor : '';
      if (bodyBg && bodyBg !== 'rgba(0, 0, 0, 0)' && bodyBg !== 'transparent') {
        S.bg = bodyBg;
      } else if (htmlBg && htmlBg !== 'rgba(0, 0, 0, 0)' && htmlBg !== 'transparent') {
        S.bg = htmlBg;
      } else {
        S.bg = '#121212';
      }
    } catch (e) {
      S.bg = '#121212';
    }
    return S.bg;
  }

  function paperColors() {
    if (S.paper) return S.paper;
    var bg = themeBg();
    var m = /rgba?\((\d+)[,\s]+(\d+)[,\s]+(\d+)/.exec(bg);
    var isDark = false;
    if (m) {
      var lum = (0.299 * +m[1] + 0.587 * +m[2] + 0.114 * +m[3]) / 255;
      isDark = lum < 0.45;
    }
    S.paper = isDark
      ? { flap: CFG.paperDark, ghost: 0.18, text: '#8A93A6' }
      : { flap: CFG.paperLight, ghost: 0.22, text: '#000000' };
    return S.paper;
  }

  /* ====================================================================== */
  /* 7. TURN TARGETS (same-chapter / next-chapter / prev-chapter)            */
  /* ====================================================================== */

  function canTurn(dir) {
    if (dir === 'next') {
      if (S.index + 1 < S.total) {
        return { allowed: true, targetKind: 'same-chapter', targetPageIndex: S.index + 1 };
      }
      if (S.chapters.hasNext !== false) {
        return { allowed: true, targetKind: 'next-chapter', targetPageIndex: 0 };
      }
      return { allowed: false, targetKind: 'same-chapter', targetPageIndex: S.index };
    }
    if (S.index > 0) {
      return { allowed: true, targetKind: 'same-chapter', targetPageIndex: S.index - 1 };
    }
    if (S.chapters.hasPrev !== false) {
      var last = 0;
      if (S.neighbors.prev && S.neighbors.prev.pages > 1) last = S.neighbors.prev.pages - 1;
      return { allowed: true, targetKind: 'prev-chapter', targetPageIndex: last };
    }
    return { allowed: false, targetKind: 'same-chapter', targetPageIndex: 0 };
  }

  /* ====================================================================== */
  /* 8. RENDERING                                                           */
  /* ====================================================================== */

  function renderCurl(turn) {
    var geo = computePageCurlGeometry(turn.direction, turn.progress, turn.fingerYRatio);
    var L = S.layers;
    var paper = paperColors();
    var isNext = turn.direction === 'next';

    // Apply opaque active theme background to each layer wrapper (not just clone box)
    var bg = themeBg();
    L.reveal.style.backgroundColor = bg;
    L.front.style.backgroundColor = bg;
    L.reveal.style.transform = 'none';
    L.reveal.style.opacity = '1';
    L.front.style.transform = 'none';
    L.front.style.opacity = '1';
    L.front.style.boxShadow = 'none';

    // 1. The page underneath (same chapter or preloaded neighbor chapter), clipped to revealed polygon.
    activateRevealClone(turn);
    L.reveal.style.clipPath = geo.revealedClipPath;
    L.reveal.style.webkitClipPath = geo.revealedClipPath;

    // 2. Shadow the curling page casts onto the revealed page.
    L.shadow.style.left = geo.shadowXPercent + '%';
    L.shadow.style.opacity = String(geo.shadowOpacity);
    L.shadow.style.transform =
      'translateX(' + (isNext ? -4 : -42) + 'px) rotate(' + geo.shadowAngleDeg + 'deg)';
    L.shadow.style.transformOrigin = 'center center';
    L.shadow.style.background = isNext
      ? 'linear-gradient(to right, rgba(0,0,0,0.68) 0%, rgba(0,0,0,0.28) 42%, transparent 100%)'
      : 'linear-gradient(to left, rgba(0,0,0,0.68) 0%, rgba(0,0,0,0.28) 42%, transparent 100%)';

    // 3. The page being turned, clipped along the moving crease.
    placeClone(S.clones.front, S.index, false);
    L.front.style.clipPath = geo.frontClipPath;
    L.front.style.webkitClipPath = geo.frontClipPath;

    // 4. The back of the curled paper: mirrored ghost text + cylindrical shading.
    // NOTE: Never apply CSS `filter: blur(...)` to flapClone because blurring a
    // multi-column <body> allocates a giant offscreen texture that crashes Chromium WebView!
    var flapClone = CFG.ghostText ? ensureFlapClone() : null;
    L.flap.style.display = 'block';
    L.flap.style.clipPath = geo.flapClipPath;
    L.flap.style.webkitClipPath = geo.flapClipPath;
    L.flap.style.backgroundColor = paper.flap;

    if (flapClone) {
      placeClone(flapClone, S.index, true);
      flapClone.style.opacity = String(paper.ghost);
    }

    var minX = Math.min(geo.topFoldX, geo.bottomFoldX, geo.flapOuterTopX, geo.flapOuterBottomX);
    var maxX = Math.max(geo.topFoldX, geo.bottomFoldX, geo.flapOuterTopX, geo.flapOuterBottomX);
    var span = Math.max(2, maxX - minX);
    var shade = L.flapShade;
    shade.style.left = minX + '%';
    shade.style.width = span + '%';

    var dark = paper.flap === CFG.paperDark;
    var dirWord = isNext ? 'to right' : 'to left';
    shade.style.background = dark
      ? 'linear-gradient(' + dirWord + ', rgba(0,0,0,0.65) 0%, rgba(36,41,54,0.82) 32%, ' +
        'rgba(92,102,122,0.44) 68%, rgba(255,255,255,0.22) 86%, rgba(0,0,0,0.78) 100%)'
      : 'linear-gradient(' + dirWord + ', rgba(0,0,0,0.22) 0%, rgba(238,229,211,0.84) 36%, ' +
        'rgba(255,255,255,0.92) 78%, rgba(0,0,0,0.28) 100%)';
  }

  function renderFlat(turn) {
    var L = S.layers;
    var p = turn.progress;
    var isNext = turn.direction === 'next';
    var style = CFG.pageAnimation;

    L.flap.style.display = 'none';
    L.shadow.style.opacity = '0';

    var bgFlat = themeBg();
    L.reveal.style.backgroundColor = bgFlat;
    L.front.style.backgroundColor = bgFlat;

    activateRevealClone(turn);
    placeClone(S.clones.front, S.index, false);

    L.reveal.style.clipPath = 'none';
    L.reveal.style.webkitClipPath = 'none';
    L.reveal.style.transform = 'none';
    L.reveal.style.opacity = '1';
    L.front.style.clipPath = 'none';
    L.front.style.webkitClipPath = 'none';
    L.front.style.transform = 'none';
    L.front.style.opacity = '1';
    L.front.style.boxShadow = 'none';

    if (style === 'SLIDE') {
      L.reveal.style.transform = 'translate3d(' + ((isNext ? 1 - p : p - 1) * 100) + '%, 0, 0)';
      L.front.style.transform = 'translate3d(' + ((isNext ? -p : p) * 100) + '%, 0, 0)';
    } else if (style === 'COVER') {
      L.front.style.transform = 'translate3d(' + ((isNext ? -p : p) * 100) + '%, 0, 0)';
      L.front.style.boxShadow = '0 0 36px rgba(0,0,0,0.55)';
    } else if (style === 'SHIFT') {
      L.reveal.style.transform = 'scale(' + (0.96 + 0.04 * p) + ')';
      L.front.style.transform = 'translate3d(' + ((isNext ? -p : p) * 100) + '%, 0, 0)';
    } else if (style === 'FADE') {
      L.reveal.style.opacity = String(p);
      L.front.style.opacity = String(1 - p);
    }
  }

  function renderTurn(turn) {
    if (turn.realBoundary) return; // retain outgoing paint until the real chapter is ready
    if (turn.liveStrip) {
      // Legacy marquee has an internal browser animation, not a CSS animation;
      // cloning/revealing it restarts the banner. Slide the real paginated
      // strip for these adjacent pages so the original animation survives.
      var fractionalPage = S.index + (turn.targetPageIndex - S.index) * turn.progress;
      if (document.body) document.body.style.setProperty('transform',
        restingTransform(fractionalPage, S.pageW), 'important');
      return;
    }
    if (!S.stage) return;
    S.stage.style.width = S.pageW + 'px';
    S.stage.style.height = viewportH() + 'px';
    if (CFG.pageAnimation === 'CURL_SHADOW') renderCurl(turn);
    else renderFlat(turn);
  }

  /* ====================================================================== */
  /* 9. TURN LIFECYCLE                                                      */
  /* ====================================================================== */

  function startTurn(direction, target, fingerYRatio) {
    if (CFG.pageAnimation === 'NONE') {
      commitTurn({
        direction: direction,
        targetKind: target.targetKind,
        targetPageIndex: target.targetPageIndex
      });
      return;
    }
    var liveStrip = liveStripNeeded(target);
    var realBoundary = realBoundaryNeeded(target);
    if (!liveStrip && !realBoundary) {
      try {
        if (!S.stage || S.stageStale) buildStage();
        if (target.targetKind !== 'same-chapter' &&
            !ensureNeighborClone(target.targetKind === 'prev-chapter' ? 'prev' : 'next')) {
          realBoundary = true;
        }
        if (!S.stage) {
          if (target.targetKind === 'same-chapter') liveStrip = true;
          else realBoundary = true;
        }
      } catch (e) {
        destroyStage();
        if (target.targetKind === 'same-chapter') liveStrip = true;
        else realBoundary = true;
      }
    }
    if (liveStrip || realBoundary) hideStage();
    S.turn = {
      direction: direction,
      progress: 0.02,
      fingerYRatio: fingerYRatio == null ? 0.56 : fingerYRatio,
      targetKind: target.targetKind,
      targetPageIndex: target.targetPageIndex,
      liveStrip: liveStrip,
      realBoundary: realBoundary,
      animating: false
    };
    if (!liveStrip && !realBoundary && S.stage) S.stage.classList.add('lexi-on');
    renderTurn(S.turn);
  }

  // Re-measure real document geometry only once a drag/animation settles.
  function flushPendingLayout() {
    if (!S.turn && !S.holdingChapter && !S.nativeStage) {
      var pending = S.pendingNeighbors;
      S.pendingNeighbors = {};
      Object.keys(pending).forEach(function(kind) {
        setNeighbor(kind, pending[kind].html, pending[kind].baseUrl);
      });
    }
    if (S.pendingLayoutRefresh && S.enabled && !S.turn && !S.holdingChapter && !S.nativeStage) {
      API.recalc();
      return true;
    }
    return false;
  }

  function commitTurn(turn) {
    var kind = turn.targetKind;
    var page = turn.targetPageIndex;
    // Only a committed turn supersedes the restored location. A cancelled
    // drag must leave that intent intact for late font/image measurements.
    var priorRatio = S.restoreRatio;
    S.restoreRatio = null;
    // Only real user turn commits reach this function; layout measurements
    // and speech/page restores do not create tactile feedback.
    callBridge('onPageTurnCommitted');

    if (kind === 'next-chapter' || kind === 'prev-chapter') {
      S.turn = null;
      S.holdingChapter = true;
      var holdSequence = ++S.chapterHoldSequence;
      S.boundaryAcknowledged = false;
      S.boundaryRestoreRatio = priorRatio;
      S.boundarySurfacePending = false;
      // Unanswered/declined requests must unlock promptly. Once native has
      // explicitly accepted, retain the revealed page until a real pending
      // surface takes ownership or the accepted request times out.
      setTimeout(function () {
        if (holdSequence === S.chapterHoldSequence && !S.boundaryAcknowledged)
          releaseBoundaryHold(holdSequence);
      }, 1500);
      var dir = kind === 'next-chapter' ? 1 : -1;
      var b = bridge();
      if (b && typeof b.onChapterBoundaryRequested === 'function') {
        callBridge('onChapterBoundaryRequested', dir, holdSequence);
      } else callBridge('onPageBoundaryReached', dir);
      return;
    }

    S.index = clamp(page, 0, S.total - 1);
    jumpTo(S.index, false);
    hideStage();
    S.turn = null;
    // The turn worked on clones. They are detached now, so the paint has to be rebuilt
    // against the live nodes or the lit word is left on a page that no longer exists.
    if (global.lexiRepaintWordHighlight) global.lexiRepaintWordHighlight();
    if (!flushPendingLayout()) notifyPageState();
  }

  function releaseBoundaryHold(sequence) {
    if (!S.holdingChapter || sequence !== S.chapterHoldSequence) return false;
    S.holdingChapter = false;
    S.boundaryAcknowledged = false;
    if (S.boundaryRestoreRatio != null) S.restoreRatio = S.boundaryRestoreRatio;
    S.boundaryRestoreRatio = null;
    S.boundarySurfacePending = false;
    ++S.chapterHoldSequence;
    if (!S.turn) {
      hideStage();
      flushPendingLayout();
    }
    return true;
  }

  function hideStage() {
    if (S.stage) S.stage.classList.remove('lexi-on');
  }

  /**
   * Animate to the end of a turn: cubic ease-out from current progress to 1 (commit)
   * or 0 (spring back). Duration scales with remaining distance with a 120 ms floor.
   */
  function animateTurn(turn, commit) {
    if (S.raf) {
      global.cancelAnimationFrame(S.raf);
      S.raf = null;
    }

    if (CFG.pageAnimation === 'NONE' || turn.realBoundary) {
      if (commit) commitTurn(turn);
      else {
        hideStage();
        if (turn.liveStrip) jumpTo(S.index, false);
        S.turn = null;
        flushPendingLayout();
      }
      return;
    }

    var startProgress = turn.progress;
    var targetProgress = commit ? 1 : 0;
    var distance = Math.abs(targetProgress - startProgress);
    var duration = Math.max(120, Math.round(CFG.speedMs * Math.max(0.32, distance)));
    var startTime = now();

    function step() {
      var t = Math.min(1, (now() - startTime) / duration);
      var eased = 1 - Math.pow(1 - t, 3);
      turn.progress = startProgress + (targetProgress - startProgress) * eased;
      turn.animating = true;
      S.turn = turn;
      renderTurn(turn);

      if (t < 1) {
        S.raf = global.requestAnimationFrame(step);
      } else {
        S.raf = null;
        turn.animating = false;
        if (commit) commitTurn(turn);
        else {
          hideStage();
          if (turn.liveStrip) jumpTo(S.index, false);
          S.turn = null;
          flushPendingLayout();
        }
      }
    }

    turn.animating = true;
    S.raf = global.requestAnimationFrame(step);
  }

  function flip(delta, fingerYRatio) {
    if (isVerticalScrollerActive()) {
      var vc = verticalController();
      if (!vc || typeof vc.step !== 'function') return false;
      var plan = vc.step(delta >= 0 ? 1 : -1, undefined, 'smooth');
      if (plan.moved) {
        userPageNavigation();
        var m = vc.getMetrics();
        S.index = m.page;
        S.total = m.total;
        return true;
      }
      if (plan.atBoundary) {
        if (plan.boundaryDir > 0 && S.chapters.hasNext === false) {
          callBridge('onPageBoundaryReached', 1);
        } else if (plan.boundaryDir > 0 && S.chapters.hasNext !== false) {
          var nextSeq = ++S.chapterHoldSequence;
          S.holdingChapter = true;
          callBridge('onChapterBoundaryRequested', 1, nextSeq);
        } else if (plan.boundaryDir < 0 && S.chapters.hasPrev !== false) {
          var prevSeq = ++S.chapterHoldSequence;
          S.holdingChapter = true;
          callBridge('onChapterBoundaryRequested', -1, prevSeq);
        }
      }
      return false;
    }
    if (!S.enabled || S.holdingChapter || (S.turn && !S.turn.animating)) return false;
    if (S.nativeCompositor) return false;
    var dir = delta >= 0 ? 'next' : 'prev';
    if (S.turn && S.turn.animating) {
      if (S.raf) {
        global.cancelAnimationFrame(S.raf);
        S.raf = null;
      }
      commitTurn(S.turn);
      S.turn = null;
      if (S.holdingChapter) return false;
    }
    var target = canTurn(dir);
    if (!target.allowed) {
      if (dir === 'next' && S.chapters.hasNext === false) {
        callBridge('onPageBoundaryReached', 1);
      }
      return false;
    }

    userPageNavigation();
    startTurn(dir, target, fingerYRatio);
    if (S.turn) animateTurn(S.turn, true);
    return true;
  }

  /* ====================================================================== */
  /* 10. GESTURE & TEXT SELECTION HANDOFF                                   */
  /* ====================================================================== */

  var G = {
    active: false,
    id: null,
    startX: 0,
    startY: 0,
    startT: 0,
    lastX: 0,
    lastT: 0,
    vx: 0,
    mode: 'pending',
    dragged: false
  };

  function selectionNonEmpty() {
    try {
      var sel = global.getSelection && global.getSelection();
      return !!(sel && !sel.isCollapsed && sel.toString().trim().length > 0);
    } catch (e) {
      return false;
    }
  }

  function onDown(x, y, id) {
    if (!S.enabled || S.holdingChapter || isVerticalScrollerActive() || S.nativeCompositor) return;
    if (selectionNonEmpty()) return;

    if (S.turn && S.turn.animating) {
      if (S.raf) {
        global.cancelAnimationFrame(S.raf);
        S.raf = null;
      }
      commitTurn(S.turn);
      S.turn = null;
      if (S.holdingChapter) return;
    }

    var t = now();
    G.active = true;
    G.id = id;
    G.startX = x;
    G.startY = y;
    G.startT = t;
    G.lastX = x;
    G.lastT = t;
    G.vx = 0;
    G.mode = 'pending';
    G.dragged = false;
  }

  function onMove(x, y, ev) {
    if (!G.active || isVerticalScrollerActive() || S.nativeCompositor) return;

    var t = now();
    var dx = x - G.startX;
    var dy = y - G.startY;
    var dt = Math.max(1, t - G.lastT);
    var instantV = (x - G.lastX) / dt;
    G.vx = G.vx === 0 ? instantV : (instantV * 0.6 + G.vx * 0.4);
    G.lastX = x;
    G.lastT = t;

    if (G.mode === 'pending') {
      var absDx = Math.abs(dx);
      var absDy = Math.abs(dy);
      if (absDx < CFG.tapSlopPx && absDy < CFG.tapSlopPx) return;

      // A held finger hands off to native text selection. A *swipe* never does:
      // a vertical swipe used to be treated as selection, which let the platform
      // pan the page offscreen. It is now swallowed instead, and the page is
      // re-pinned, so up/down gestures leave the reader exactly where it was.
      if (t - G.startT > CFG.longPressMs) {
        G.mode = 'select';
        return;
      }
      // 1.15 rather than 1.0 so a deliberate sideways turn with a little drift
      // still counts as a turn.
      if (absDy > absDx * 1.15) {
        G.mode = 'vertical';
        pinScroll();
        if (ev && ev.preventDefault) ev.preventDefault();
        return;
      }

      var dir = isRtlRoot() ? (dx > 0 ? 'next' : 'prev') : (dx < 0 ? 'next' : 'prev');
      var target = canTurn(dir);
      if (!target.allowed) {
        G.active = false;
        if (dir === 'next' && S.chapters.hasNext === false) {
          callBridge('onPageBoundaryReached', 1);
        }
        return;
      }
      G.mode = 'curl';
      G.dragged = true;
      userPageNavigation();
      startTurn(dir, target, clamp(y / viewportH(), 0.05, 0.95));
      if (!S.turn) {
        G.active = false;
        return;
      }
    }

    if (G.mode === 'vertical') {
      // Keep swallowing the gesture and keep the page pinned for its whole length.
      pinScroll();
      if (ev && ev.preventDefault) ev.preventDefault();
      return;
    }

    if (G.mode !== 'curl') return;
    if (ev && ev.preventDefault) ev.preventDefault();

    var W = Math.max(1, S.pageW);
    var progress = Math.min(0.99, Math.max(0.01, Math.abs(dx) / (W * CFG.dragGain)));
    S.turn.progress = progress;
    S.turn.fingerYRatio = clamp(y / viewportH(), 0.05, 0.95);
    S.turn.animating = false;
    renderTurn(S.turn);
  }

  function onUp(x, y) {
    if (!G.active) return;
    G.active = false;

    if (G.mode === 'curl' && S.turn) {
      // 400 ms capture-phase click-swallow guard after drags so synthesized clicks
      // never double-trigger tap handlers.
      S.suppressClickUntil = now() + 400;
      var commit = shouldCommitPageTurn(S.turn.progress, G.vx, S.turn.direction, isRtlRoot());
      animateTurn(S.turn, commit);
      return;
    }

    if (G.mode === 'vertical') {
      // Swallow the synthesized click that follows a swipe, so a vertical drag
      // never opens a footnote or a link.
      S.suppressClickUntil = now() + 400;
      pinScroll();
      G.mode = 'pending';
      return;
    }

    G.mode = 'pending';
  }

  function suppressClick(ev) {
    if (now() > S.suppressClickUntil) return;
    S.suppressClickUntil = 0;
    if (ev) {
      ev.preventDefault();
      ev.stopImmediatePropagation();
      ev.stopPropagation();
    }
  }

  function bindGestures() {
    if (S.bound) return;
    S.bound = true;

    global.addEventListener('click', suppressClick, true);

    // Belt and braces for the case the gesture path cannot cover: if the WebView
    // scrolls the document anyway (its scrolling is the platform's own and is not
    // governed by our CSS), put the page straight back.
    global.addEventListener('scroll', function () {
      if (!S.enabled || isVerticalScrollerActive()) return;
      if (global.scrollX || global.scrollY) pinScroll();
    }, { passive: true });

    if (global.PointerEvent) {
      document.addEventListener('pointerdown', function (e) {
        if (e.pointerType === 'mouse' && e.button !== 0) return;
        onDown(e.clientX, e.clientY, e.pointerId);
      }, true);
      document.addEventListener('pointermove', function (e) {
        onMove(e.clientX, e.clientY, e);
      }, { capture: true, passive: false });
      document.addEventListener('pointerup', function (e) {
        onUp(e.clientX, e.clientY);
      }, true);
      document.addEventListener('pointercancel', function () {
        G.active = false;
        G.mode = 'pending';
        if (S.turn && !S.turn.animating) {
          hideStage();
          if (S.turn.liveStrip) jumpTo(S.index, false);
          S.turn = null;
          flushPendingLayout();
        }
      }, true);
      return;
    }

    document.addEventListener('touchstart', function (e) {
      var t0 = e.changedTouches[0];
      onDown(t0.clientX, t0.clientY, t0.identifier);
    }, { capture: true, passive: true });

    document.addEventListener('touchmove', function (e) {
      var t0 = e.changedTouches[0];
      onMove(t0.clientX, t0.clientY, e);
    }, { capture: true, passive: false });

    document.addEventListener('touchend', function (e) {
      var t0 = e.changedTouches[0];
      onUp(t0.clientX, t0.clientY);
    }, { capture: true, passive: true });
  }

  /* ====================================================================== */
  /* 11. NEIGHBOUR CHAPTERS (Seamless peel across chapter boundaries)       */
  /* ====================================================================== */

  function rebaseAssets(root, baseUrl) {
    if (!baseUrl) return;
    var nodes = root.querySelectorAll('[src],[href],[xlink\\:href],[poster]');
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      ['src', 'href', 'poster'].forEach(function (attr) {
        var v = n.getAttribute(attr);
        if (v && !/^(https?:|data:|blob:|#|javascript:)/i.test(v)) {
          try { n.setAttribute(attr, new URL(v, baseUrl).href); } catch (e) {}
        }
      });
      var xl = n.getAttribute('xlink:href');
      if (xl && !/^(https?:|data:|blob:|#)/i.test(xl)) {
        try { n.setAttribute('xlink:href', new URL(xl, baseUrl).href); } catch (e) {}
      }
    }
  }

  function extractBodyInnerHtml(rawHtml) {
    if (!rawHtml) return '';
    try {
      if (typeof DOMParser !== 'undefined') {
        var doc = new DOMParser().parseFromString(rawHtml, 'text/html');
        if (doc && doc.body) return doc.body.innerHTML || rawHtml;
      }
    } catch (e) {}
    var m = /<body[^>]*>([\s\S]*?)<\/body>/i.exec(rawHtml);
    return m ? m[1] : rawHtml;
  }

  function extractBodyClass(rawHtml) {
    try {
      if (typeof DOMParser !== 'undefined') {
        var doc = new DOMParser().parseFromString(rawHtml, 'text/html');
        if (doc && doc.body) return doc.body.className || '';
      }
    } catch (e) {}
    var bodyTag = /<body\b[^>]*>/i.exec(rawHtml || '');
    var attr = bodyTag && /\bclass\s*=\s*(["'])([\s\S]*?)\1/i.exec(bodyTag[0]);
    return attr ? attr[2] : '';
  }

  function setNeighbor(kind, html, baseUrl) {
    if (S.turn || S.holdingChapter || S.nativeStage) {
      S.pendingNeighbors[kind] = {html: html, baseUrl: baseUrl};
      return;
    }
    var existing = S.neighbors[kind];
    if (existing && existing.html === html && existing.baseUrl === baseUrl) return;
    if (!html) {
      S.neighbors[kind] = null;
      S.stageStale = true;
      return;
    }
    // No preview is built for an ambiguous publication document. A real
    // pending chapter is loaded natively only after a committed turn.
    var cloneSafe = neighborCloneSafe(html, baseUrl);
    var cleanBodyHtml = '';
    var bodyClass = extractBodyClass(html);
    if (cloneSafe) {
      var holder = document.createElement('div');
      holder.innerHTML = extractBodyInnerHtml(html);
      var scripts = holder.querySelectorAll('script,noscript,template,#lexi-turn-stage');
      for (var i = 0; i < scripts.length; i++) {
        if (scripts[i].parentNode) scripts[i].parentNode.removeChild(scripts[i]);
      }
      rebaseAssets(holder, baseUrl);
      markNumericLinks(holder);
      stripIds(holder);
      cleanBodyHtml = holder.innerHTML;
      cloneSafe = !!String(cleanBodyHtml || '').trim();
    }

    // Probe only a preview whose publication styles/context can match.
    var pages = 1;
    if (kind === 'prev' && cloneSafe) {
      try {
        var probe = document.createElement('body');
        probe.className = cloneClassName(bodyClass);
        probe.style.cssText = 'position:absolute;left:-99999px;top:0;visibility:hidden;';
        prepareClone(probe);
        probe.innerHTML = cleanBodyHtml;
        if(global.lexiApplyPublisherFontsTo)global.lexiApplyPublisherFontsTo(probe);
        if(global.lexiApplyReadingAidsTo && global.__lexiReadingAids)
          global.lexiApplyReadingAidsTo(probe,global.__lexiReadingAids.bionic,global.__lexiReadingAids.firstWord);
        document.documentElement.appendChild(probe);
        if(global.lexiApplyTypographyAidsTo && global.__lexiTypographyConfig)
          global.lexiApplyTypographyAidsTo(probe, global.__lexiTypographyConfig);
        pages = Math.max(1, Math.ceil((probe.scrollWidth * condenseScale() - 2) / Math.max(1, S.pageW)));
        document.documentElement.removeChild(probe);
        S.neighborLayoutDirty=false;
      } catch (e) { cloneSafe = false; } finally {
        if (probe && probe.parentNode) probe.parentNode.removeChild(probe);
      }
    }

    S.neighbors[kind] = { html: html, bodyHtml: cleanBodyHtml, bodyClass: bodyClass, baseUrl: baseUrl, pages: pages,
      cloneSafe: cloneSafe
    };
    if (S.clones) {
      if (kind === 'next' && S.clones.neighborNext) {
        if (S.clones.neighborNext.parentNode) S.clones.neighborNext.parentNode.removeChild(S.clones.neighborNext);
        S.clones.neighborNext = null;
      }
      if (kind === 'prev' && S.clones.neighborPrev) {
        if (S.clones.neighborPrev.parentNode) S.clones.neighborPrev.parentNode.removeChild(S.clones.neighborPrev);
        S.clones.neighborPrev = null;
      }
    }
  }

  /* ====================================================================== */
  /* 12. PUBLIC API                                                         */
  /* ====================================================================== */

  var API = {
    layoutGeometry: layoutGeometry,
    installed: true,
    version: S.version,

    /**
     * Put this engine's stylesheet back at the end of <head> and re-measure.
     *
     * The reader injects its theme and the reader's custom CSS *after* this script has
     * styled the page, and those rules are !important too. The theme carries
     * `html { overflow-x: auto }` for Continuous Flow, which on this surface turns the
     * column strip into a scroller: the browser moves it and translate3d moves it again,
     * so pages land blank or half off-screen. Re-appending puts this sheet last, where
     * `overflow: hidden` wins again.
     */
    reassertStyles: function (remeasure) {
      if (S.nativeStage) { S.pendingLayoutRefresh = true; return API; }
      applyModeStyles();
      if (S.enabled && remeasure !== false) API.recalc();
      return API;
    },

    init: function (opts) {
      if (opts) API.configure(opts);
      applyModeStyles();
      bindGestures();
      return API;
    },

    configure: function (opts) {
      if (!opts) return API;
      if (opts.pageAnimation) CFG.pageAnimation = String(opts.pageAnimation);
      if (typeof opts.speedMs === 'number' && opts.speedMs > 0) {
        CFG.speedMs = clamp(Math.round(opts.speedMs), 150, 600);
      }
      var layoutChanged = false;
      function setLayoutOption(key, value) {
        if (CFG[key] !== value) { CFG[key] = value; layoutChanged = true; }
      }
      if (typeof opts.marginPx === 'number' && opts.marginPx > 0) {
        setLayoutOption('marginPx', clamp(Math.round(opts.marginPx), 8, 64));
        if (typeof opts.marginLeftPx !== 'number') setLayoutOption('marginLeftPx', null);
        if (typeof opts.marginRightPx !== 'number') setLayoutOption('marginRightPx', null);
      }
      ['marginLeftPx','marginRightPx','marginTopPx','marginBottomPx'].forEach(function(key){
        if (typeof opts[key] === 'number' && isFinite(opts[key]))
          setLayoutOption(key, clamp(Math.round(opts[key]), 0, key === 'marginTopPx' || key === 'marginBottomPx' ? 96 : 64));
      });
      if (typeof opts.wideSpread === 'boolean') setLayoutOption('wideSpread', opts.wideSpread);
      if (typeof opts.condensePct === 'number' && isFinite(opts.condensePct)) {
        setLayoutOption('condensePct', clamp(Math.round(opts.condensePct), 75, 125));
      }
      if (layoutChanged) { S.stageStale = true; S.neighborLayoutDirty=true; if (S.nativeStage) { S.nativeStage = null; API.recalc(); } else applyModeStyles(); }
      if (typeof opts.dragGain === 'number' && opts.dragGain > 0) CFG.dragGain = opts.dragGain;
      if (typeof opts.ghostText === 'boolean') {
        CFG.ghostText = opts.ghostText;
        if (!opts.ghostText) S.stageStale = true;
      }
      if (opts.paperLight) CFG.paperLight = opts.paperLight;
      if (opts.paperDark) CFG.paperDark = opts.paperDark;
      return API;
    },

    setStyle: function (name) {
      CFG.pageAnimation = String(name || 'CURL_SHADOW');
      if (CFG.pageAnimation === 'NONE' && S.turn) {
        commitTurn(S.turn);
        S.turn = null;
      }
      return API;
    },

    setSpeed: function (ms) {
      if (typeof ms === 'number' && ms > 0) {
        CFG.speedMs = clamp(Math.round(ms), 150, 600);
      }
      return API;
    },

    setMarginPx: function (px) {
      if (typeof px === 'number' && px > 0) {
        var clamped = clamp(Math.round(px), 8, 64);
        if (clamped !== CFG.marginPx || CFG.marginLeftPx !== null || CFG.marginRightPx !== null) {
          CFG.marginPx = clamped;
          CFG.marginLeftPx = null;
          CFG.marginRightPx = null;
          S.neighborLayoutDirty=true;
          S.nativeStage = null;
          applyModeStyles();
          API.recalc();
        }
      }
      return API;
    },

    setCondensePct: function (pct) {
      if (typeof pct === 'number' && isFinite(pct)) {
        var clamped = clamp(Math.round(pct), 75, 125);
        if (clamped !== CFG.condensePct) {
          CFG.condensePct = clamped;
          S.stageStale = true;
          S.neighborLayoutDirty = true;
          S.nativeStage = null;
          applyModeStyles();
          API.recalc();
        }
      }
      return API;
    },

    setEnabled: function (on) {
      var next = !!on;
      S.enabled = next;
      S.nativeStage = null;
      global.__lexiPagedMode = next;
      applyModeStyles();
      if (S.enabled) {
        S.pageW = pageStep();
        API.recalc(S.index);
      } else {
        if (S.raf) {
          global.cancelAnimationFrame(S.raf);
          S.raf = null;
        }
        S.turn = null;
        S.pendingLayoutRefresh = false;
        S.pendingNeighbors = {};
        S.compatibilityMedia = [];
        S.holdingChapter = false;
        S.boundaryRestoreRatio = null;
        ++S.chapterHoldSequence;
        destroyStage();
        if (document.body) document.body.style.transform = '';
      }
      return API;
    },

    isEnabled: function () {
      return S.enabled;
    },

    /** Capture a visible text fragment before styles change. No capture during
     * an active gesture or chapter handoff: explicit navigation always wins. */
    captureStyleAnchor: function () {
      S.styleAnchor = null;
      // A font change can alter the previous chapter's page count without
      // changing the viewport width. Refresh its single probe on the final recalc.
      S.neighborLayoutDirty=true;
      if (!S.enabled || S.turn || S.holdingChapter || S.nativeStage || !document.body) return API;
      var vApi = verticalController();
      if (vApi && (isVerticalScrollerActive() || (vApi.isActive && vApi.isActive()))) {
        var vIdx = vApi.getVisibleSentenceIndex ? vApi.getVisibleSentenceIndex() : -1;
        if (typeof vIdx === 'number' && vIdx >= 0) {
          var vEl = document.querySelector('.lexi-s[data-idx="' + vIdx + '"]');
          if (vEl) {
            S.styleAnchor = { element: vEl, range: null, relativeLine: 0, fromVertical: true };
            return API;
          }
        }
      }
      S.styleAnchor = findVisibleAnchor();
      return API;
    },

    /**
     * Exact page-count calculation (`column-width + column-gap`).
     * Retains the saved ratio through late measurements, even after the first
     * visible frame. Only explicit navigation replaces the destination.
     */
    recalc: function (jumpToPage) {
      // Background image/font/viewport/style refreshes must not destroy an
      // active turn (which otherwise snaps back to the original page). A
      // numeric explicit navigation request still takes precedence.
      if ((S.turn || S.holdingChapter || S.nativeStage) && typeof jumpToPage !== 'number') {
        S.pendingLayoutRefresh = true;
        return API;
      }
      S.pendingLayoutRefresh = false;
      if (typeof jumpToPage === 'number') {
        S.nativeStage = null;
        S.styleAnchor = null;
        S.holdingChapter = false;
        S.boundaryRestoreRatio = null;
        ++S.chapterHoldSequence;
        S.restoreRatio = jumpToPage === -1 ? 1 : null;
      }
      if (typeof global.__lexiPagedMode === 'boolean' && global.__lexiPagedMode !== S.enabled) {
        S.enabled = global.__lexiPagedMode;
      }
      if (!S.enabled) {
        applyModeStyles();
        return API;
      }
      // Height is memoized for turn frames; invalidate before measuring reflow.
      S.vh = 0;
      var nextViewportW = viewportW(), nextViewportH = viewportH();
      if (typeof jumpToPage !== 'number' && !S.styleAnchor && S.measuredViewportW > 0 &&
          (nextViewportW !== S.measuredViewportW || nextViewportH !== S.measuredViewportH)) {
        // Native resize can happen before JS sees the new dimensions. Use the
        // prior committed page's fragment, not geometry captured after reflow.
        S.styleAnchor = S.viewportAnchor;
        S.neighborLayoutDirty = true;
      }
      S.measuredViewportW = nextViewportW;
      S.measuredViewportH = nextViewportH;
      var hadCompatibilityEdits = S.compatibilityEdits.length > 0 || (S.fragmentedCount || 0) > 0;
      restoreCompatibilityEdits();
      applyModeStyles();
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        global.__lexiPagedMode = true;
        if (vc) {
          if (jumpToPage === -1) {
            vc.goToRatio(1, 'instant');
          } else if (typeof jumpToPage === 'number' && jumpToPage > 0) {
            vc.goToPage(jumpToPage, 'instant');
          } else if (S.restoreRatio != null) {
            vc.goToRatio(S.restoreRatio, 'instant');
          } else if (typeof jumpToPage === 'number' && jumpToPage === 0) {
            vc.goToLogicalPos(0, 'instant');
          } else {
            vc.emitPosition();
          }
          var vm = vc.getMetrics();
          S.index = vm.page;
          S.total = vm.total;
          global.__lexiCurrentPage = S.index;
          global.__lexiTotalPages = S.total;
        }
        S.compatibility = {
          cloneSafe: false,
          reasons: ['writing-axis'],
          corrections: 0,
          unresolved: false,
          neighborSafe: false,
          bands: []
        };
        S.layoutRevision++;
        flushPendingLayout();
        return API;
      }
      if (global.lexiApplyTypographyAids && document.body && global.__lexiTypographyConfig) {
        global.lexiApplyTypographyAids(document.body, global.__lexiTypographyConfig);
      }
      markNumericLinks(document.body);
      var prevPageW = S.pageW;
      var prevStrip = activeStrip(prevPageW);
      var prevTranslateX = currentTranslateX(prevStrip, S.index);
      var prevScale = prevStrip.condenseScale;
      S.pageW = pageStep();
      assessCompatibility(layoutGeometry(nextViewportW, nextViewportH, CFG));
      if ((hadCompatibilityEdits || S.compatibility.corrections) && !S.styleAnchor && typeof jumpToPage !== 'number' && S.restoreRatio == null) {
        S.styleAnchor = S.viewportAnchor;
      }
      var total = measureTotal();
      S.total = total;

      // Previous reveal must use the same typography, even when width is unchanged.
      // One probe per explicit geometry change, never on paint-only changes or every turn.
      if ((prevPageW !== S.pageW || S.neighborLayoutDirty) && S.neighbors.prev && S.neighbors.prev.cloneSafe && S.neighbors.prev.bodyHtml) {
        try {
          var probe = document.createElement('body');
          probe.className = cloneClassName(S.neighbors.prev.bodyClass);
          probe.style.cssText = 'position:absolute;left:-99999px;top:0;visibility:hidden;';
          prepareClone(probe);
          probe.innerHTML = S.neighbors.prev.bodyHtml;
          if(global.lexiApplyPublisherFontsTo)global.lexiApplyPublisherFontsTo(probe);
          if (global.lexiApplyReadingAidsTo && global.__lexiReadingAids)
            global.lexiApplyReadingAidsTo(probe, global.__lexiReadingAids.bionic, global.__lexiReadingAids.firstWord);
          document.documentElement.appendChild(probe);
          if (global.lexiApplyTypographyAidsTo && global.__lexiTypographyConfig)
            global.lexiApplyTypographyAidsTo(probe, global.__lexiTypographyConfig);
          S.neighbors.prev.pages = Math.max(1, Math.ceil((probe.scrollWidth * condenseScale() - 2) / Math.max(1, S.pageW)));
          document.documentElement.removeChild(probe);
          S.neighborLayoutDirty=false;
        } catch (e) { S.neighbors.prev.cloneSafe = false; } finally {
          if (probe && probe.parentNode) probe.parentNode.removeChild(probe);
        }
      } else if(!S.neighbors.prev) S.neighborLayoutDirty=false;

      var target;
      var styleAnchorPage = null;
      var anchor = S.styleAnchor;
      S.styleAnchor = null;
      if (anchor && typeof jumpToPage !== 'number') {
        try {
          var rect = anchor.range ? anchor.range.getBoundingClientRect() : null;
          var hasValidRect = rect && isFinite(rect.left) && isFinite(rect.right) &&
            (rect.right > rect.left || (rect.right === rect.left && rect.bottom > rect.top));
          if (!hasValidRect) {
            var rects = sentenceRects(anchor.element);
            rect = rects[Math.min(rects.length - 1, Math.floor(anchor.relativeLine * rects.length))];
          }
          if (rect && isFinite(rect.left) && isFinite(rect.right) && rect.bottom > rect.top) {
            // The old resting translation (prevTranslateX, prevScale) is still applied during this read;
            // when coming from LOGICAL_SCROLLER_X, body had no column strip translation.
            var anchorTx = anchor.fromVertical ? 0 : prevTranslateX;
            var anchorScale = anchor.fromVertical ? 1 : prevScale;
            styleAnchorPage = logicalPageFromScreenRect(rect, anchorTx, anchorScale, activeStrip(S.pageW));
            // Replace the old fraction only for a deliberate typography change.
            S.restoreRatio = null;
          }
        } catch (e) {}
      }
      if (styleAnchorPage != null) {
        target = styleAnchorPage;
      } else if (S.restoreRatio != null) {
        target = Math.round(clamp(S.restoreRatio, 0, 1) * Math.max(0, total - 1));
      } else if (jumpToPage === -1) {
        target = total - 1;
      } else if (typeof jumpToPage === 'number' && jumpToPage >= 0) {
        target = Math.min(total - 1, jumpToPage);
      } else {
        target = Math.max(0, Math.min(total - 1, S.index));
      }

      S.index = clamp(target, 0, Math.max(0, total - 1));
      S.stageStale = true;
      S.bg = null;
      S.vh = 0;
      S.paper = null;
      if (S.turn) {
        if (S.raf) {
          global.cancelAnimationFrame(S.raf);
          S.raf = null;
        }
        S.turn = null;
      }
      destroyStage();

      global.__lexiPagedMode = true;
      jumpTo(S.index, false);
      updateCompatibilityBands();
      flushPendingLayout();
      notifyPageState();
      return API;
    },

    goToPage: function (idx, animate) {
      if (!S.enabled) return API;
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        if (vc) {
          var m = vc.goToPage(idx, animate ? 'smooth' : 'instant');
          if (m) { S.index = m.page; S.total = m.total; }
        }
        S.styleAnchor = null;
        S.restoreRatio = null;
        return API;
      }
      S.styleAnchor = null;
      S.restoreRatio = null;
      return moveToPage(idx, animate);
    },

    /** 0..1 of the currently visible page. */
    getRatio: function () {
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        return vc ? vc.getRatio() : 0;
      }
      return S.total <= 1 ? 0 : S.index / Math.max(1, S.total - 1);
    },

    /** Unquantized resume intent, until the reader actually navigates. */
    getSavedRatio: function () {
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        return vc ? vc.getSavedRatio() : 0;
      }
      return S.restoreRatio == null ? API.getRatio() : S.restoreRatio;
    },

    /** Restore without letting a temporary page count overwrite the bookmark. */
    goToRatio: function (ratio, animate) {
      if (!S.enabled) return API;
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        var clamped = clamp(typeof ratio === 'number' && isFinite(ratio) ? ratio : 0, 0, 1);
        S.styleAnchor = null;
        S.restoreRatio = clamped;
        if (vc) {
          var m = vc.goToRatio(clamped, animate ? 'smooth' : 'instant');
          if (m) { S.index = m.page; S.total = m.total; }
        }
        return API;
      }
      S.styleAnchor = null;
      S.restoreRatio = clamp(typeof ratio === 'number' && isFinite(ratio) ? ratio : 0, 0, 1);
      return moveToPage(Math.round(S.restoreRatio * Math.max(0, S.total - 1)), animate);
    },

    flip: function (delta, fingerYRatio) {
      return flip(delta, fingerYRatio);
    },

    /**
     * Resolves which page index owns a DOM element under viewport-locked
     * translate3d(-S.index * S.pageW, 0, 0) positioning.
     */
    pageForElement: function (el) {
      if (!el || !el.getBoundingClientRect) return S.index;
      var strip = activeStrip(S.pageW);
      var rect = el.getBoundingClientRect();
      var tX = currentTranslateX(strip, S.index);
      return logicalPageFromScreenRect(rect, tX, strip.condenseScale, strip);
    },

    getVisibleSentenceIndex: function () {
      if (isVerticalScrollerActive()) {
        var vc = verticalController();
        return vc ? vc.getVisibleSentenceIndex() : -1;
      }
      return visibleSentenceIndex();
    },

    setSpeechFollow: function (enabled) {
      S.speechFollowSuppressed = !enabled;
      return API;
    },

    /** Explicit slider jumps are user navigation, unlike sentence following. */
    goToUserPage: function (idx) {
      userPageNavigation();
      return API.goToPage(idx, false);
    },

    getState: function () {
      return {
        enabled: S.enabled,
        layoutRevision: S.layoutRevision,
        compatibility: { cloneSafe: S.compatibility.cloneSafe, corrections: S.compatibility.corrections,
          tablesWrapped: S.compatibility.tablesWrapped || 0,
          tablesScrolled: S.compatibility.tablesScrolled || 0,
          unresolved: S.compatibility.unresolved, reasons: S.compatibility.reasons.slice() },
        page: S.index,
        total: S.total,
        ratio: API.getRatio(),
        savedRatio: API.getSavedRatio(),
        pageW: S.pageW,
        axis: S.axis ? S.axis.axis : 'horizontal-ltr',
        effectiveRenderer: S.effectiveRenderer || 'HORIZONTAL_PAGED',
        nativeCompositor: !!S.nativeCompositor,
        isRtl: isRtlRoot(),
        isVertical: isVerticalScrollerActive(),
        condensePct: clamp(Math.round(CFG.condensePct == null ? 100 : CFG.condensePct), 75, 125),
        condenseScale: condenseScale(),
        style: CFG.pageAnimation,
        speedMs: CFG.speedMs,
        turning: !!(S.turn && S.turn.animating),
        progress: S.turn ? S.turn.progress : 0,
        direction: S.turn ? S.turn.direction : null,
        fingerYRatio: S.turn ? S.turn.fingerYRatio : null,
        targetKind: S.turn ? S.turn.targetKind : null,
        targetPageIndex: S.turn ? S.turn.targetPageIndex : null
      };
    },

    acknowledgeBoundary: function (sequence, accepted) {
      if (!S.holdingChapter || sequence !== S.chapterHoldSequence) return false;
      if (!accepted) return releaseBoundaryHold(sequence);
      if (S.boundaryAcknowledged) return true;
      S.boundaryAcknowledged = true;
      setTimeout(function () {
        if (sequence === S.chapterHoldSequence && !S.boundarySurfacePending)
          releaseBoundaryHold(sequence);
      }, 8000);
      return true;
    },

    // Native's existing two-WebView handoff owns display after a candidate is
    // actually allocated. Its watchdog, not a JS timer, manages terminal errors.
    confirmBoundarySurface: function () {
      if (S.holdingChapter) {
        S.boundaryAcknowledged = true;
        S.boundarySurfacePending = true;
      }
    },

    cancelBoundarySurface: function () {
      releaseBoundaryHold(S.chapterHoldSequence);
    },

    setChapters: function (opts) {
      if (!opts) return API;
      if (typeof opts.hasPrev === 'boolean') S.chapters.hasPrev = opts.hasPrev;
      if (typeof opts.hasNext === 'boolean') S.chapters.hasNext = opts.hasNext;
      return API;
    },

    setNeighbor: function (kind, html, baseUrl) {
      if (kind === 'next' || kind === 'prev') setNeighbor(kind, html, baseUrl);
      return API;
    },

    /** Palette or texture change: no page remeasurement, no reported position
     * change, and never discard a stage in the middle of a turn. */
    refreshPaint: function () {
      S.bg = null;
      S.vh = 0;
      S.paper = null;
      S.stageStale = true;
      if (!S.turn && !S.holdingChapter && !S.nativeStage) destroyStage();
      return API;
    },

    /** Call after anything mutates the chapter DOM (highlights, terms, bionic, theme). */
    invalidate: function () {
      if (S.turn) return API;
      S.bg = null;
      S.vh = 0;
      S.paper = null;
      destroyStage();
      return API;
    },

    /**
     * Enables/disables native viewport-snapshot compositor ownership for
     * HORIZONTAL_PAGED turns. When true, JS stays authoritative for pagination,
     * targets, revisions, and LOGICAL_SCROLLER_X, while native owns gesture
     * drag and all visual turn animations (retiring the JS live-strip Slide
     * bypass on media/marquee pages).
     */
    setNativeCompositorEnabled: function (on) {
      S.nativeCompositor = !!on;
      if (!on && S.nativeStage) { S.nativeStage = null; jumpTo(S.index, false); flushPendingLayout(); }
      if (S.nativeCompositor) {
        G.active = false;
        G.mode = 'pending';
        if (S.raf) {
          global.cancelAnimationFrame(S.raf);
          S.raf = null;
        }
        S.turn = null;
        hideStage();
      }
      return API;
    },

    /**
     * Returns logical turn target metadata for the native compositor without
     * mutating page state, persisting progress, or triggering animations.
     */
    getNativeTurnInfo: function (delta, includePaintProof) {
      var vertical = isVerticalScrollerActive();
      var dir = (delta || 0) >= 0 ? 'next' : 'prev';
      var paper = paperColors();
      var target = (!S.enabled || vertical || S.holdingChapter || S.nativeStage)
        ? { allowed: false, targetKind: 'same-chapter', targetPageIndex: S.index }
        : canTurn(dir);
      var marker = document.head && document.head.querySelector('meta[name="lexi-chapter-load"]');
      var token = marker ? marker.getAttribute('content') : '';
      return JSON.stringify({
        allowed: !!target.allowed,
        targetKind: target.targetKind,
        targetPageIndex: target.targetPageIndex,
        page: S.index,
        total: S.total,
        layoutRevision: S.layoutRevision,
        isRtl: isRtlRoot(),
        isVertical: vertical,
        effectiveRenderer: S.effectiveRenderer || 'HORIZONTAL_PAGED',
        hasPrev: S.chapters.hasPrev !== false,
        hasNext: S.chapters.hasNext !== false,
        documentToken: token,
        captureProof: !vertical && target.allowed && includePaintProof !== false ? nativeCaptureProof() : null,
        bg: themeBg(),
        isDark: paper.flap === CFG.paperDark
      });
    },

    /**
     * Positions the live paginated strip to `page` for native bitmap capture
     * underneath the outgoing snapshot. Does NOT persist progress, clear
     * restoreRatio, or emit onPageTurnCommitted / onPagedPositionChanged.
     */
    stageNativeTarget: function (page, expectedRevision, sequence, fromPage) {
      if (!S.enabled || isVerticalScrollerActive() || S.nativeStage ||
          expectedRevision !== S.layoutRevision || fromPage !== S.index ||
          !Number.isSafeInteger(sequence) || sequence <= S.lastNativeSequence ||
          !Number.isInteger(page) || page < 0 || page >= S.total || page === fromPage) return false;
      S.lastNativeSequence = sequence;
      S.nativeStage = { page: page, from: fromPage, revision: expectedRevision, sequence: sequence };
      jumpTo(page, false);
      return true;
    },

    /** A staged turn can be consumed once; Instant may commit only from its stated origin. */
    commitNativeTarget: function (page, expectedRevision, sequence, fromPage) {
      if (!S.enabled || isVerticalScrollerActive() || expectedRevision !== S.layoutRevision ||
          fromPage !== S.index || !Number.isSafeInteger(sequence) ||
          !Number.isInteger(page) || page < 0 || page >= S.total || page === fromPage) return false;
      var staged = S.nativeStage;
      if (staged) {
        if (staged.sequence !== sequence || staged.page !== page ||
            staged.revision !== expectedRevision || staged.from !== fromPage) return false;
      } else {
        if (sequence <= S.lastNativeSequence) return false;
        S.lastNativeSequence = sequence;
      }
      S.nativeStage = null;
      S.restoreRatio = null;
      S.index = page;
      userPageNavigation();
      jumpTo(S.index, false);
      hideStage();
      S.turn = null;
      // Late layout must follow the destination, not the origin's retained text anchor.
      S.viewportAnchor = findVisibleAnchor();
      callBridge('onPageTurnCommitted');
      if (global.lexiRepaintWordHighlight) global.lexiRepaintWordHighlight();
      if (!flushPendingLayout()) notifyPageState();
      return true;
    },

    /** Restore only the transaction that owns the staging transform. */
    cancelNativeTarget: function (page, sequence) {
      var staged = S.nativeStage;
      if (!S.enabled || isVerticalScrollerActive() || !staged ||
          staged.sequence !== sequence || staged.from !== page) return false;
      S.nativeStage = null;
      jumpTo(S.index, false);
      hideStage();
      S.turn = null;
      flushPendingLayout();
      return true;
    },

    /** Capture proof contains geometry and colors only, never publication text. */
    getNativeCaptureProof: function (includeBoxes) {
      return JSON.stringify(nativeCaptureProof(includeBoxes));
    },

    geometry: function (dir, progress, fingerYRatio) {
      return computePageCurlGeometry(dir, progress, fingerYRatio);
    },

    shouldCommit: function (progress, velocity, dir) {
      return shouldCommitPageTurn(progress, velocity, dir);
    },

    _internal: S
  };

  /* ====================================================================== */
  /* 13. GLOBAL WIRING FOR THE PAGED SURFACE                                */
  /* ====================================================================== */

  function installGlobals() {
    global.__lexiPagedMode = true;
    // 3-zone tap navigation is retired: tapping anywhere toggles reader controls cleanly.
    global.__lexiTapZonesEnabled = false;
    // Prevent legacy buildThemeInjectionScript from wrapping lexiFlipPage with
    // `window.lexiPageAnimate(delta)` (which runs `document.body.animate({transform: translateX(0px)})`
    // and destroys the resting `translate3d(-pageIndex * pageW, 0, 0)` position + crashes WebView)!
    global.__lexiFlipWrapped = true;

    global.lexiPageAnimate = function () {
      // No-op in the paged reader Paged Engine: all animations run inside #lexi-turn-stage
    };

    global.lexiChapterIn = function () {
      // No-op in the paged reader Paged Engine: never animate document.body.transform
    };

    global.lexiFlipPage = function (delta) {
      return flip(delta || 0);
    };

    global.lexiGoToPage = function (pageIdx, animate) {
      return API.goToPage(pageIdx, !!animate);
    };

    global.lexiRecalcPagination = function (jumpToPage) {
      return API.recalc(jumpToPage);
    };

    global.lexiScrollToAnchor = function (anchorId) {
      if (!anchorId) return;
      var anchor = document.getElementById(anchorId) ||
        (document.getElementsByName ? document.getElementsByName(anchorId)[0] : null);
      if (anchor) {
        if (isVerticalScrollerActive()) {
          var vc = verticalController();
          if (vc) vc.scrollToElement(anchor, 'start', 'instant');
          return;
        }
        var targetPage = API.pageForElement(anchor);
        API.goToPage(targetPage, false);
      }
    };

    /* ---- TTS word paint ------------------------------------------------
     * Same contract as the injected reader helpers, re-installed here because this file
     * overrides the globals. The paint is a character range inside a sentence span, held
     * in the CSS Custom Highlight API and rebuilt after every clone/commit, because the
     * page-curl stage works on copies of the DOM: a Range points at one node, and a
     * cloned node is a different node.
     */
    global.__lexiWordPaint = global.__lexiWordPaint || null;

    global.lexiWordPaintSupported = function () {
      return !!(global.CSS && global.CSS.highlights && global.Highlight);
    };

    global.lexiWordPaintBegin = function (sentIdx) {
      if (!(sentIdx >= 0)) { global.lexiWordPaintClear(); return; }
      if (global.CSS && global.CSS.highlights) {
        global.CSS.highlights.delete('lexi-tts-word');
      }
      global.__lexiWordPaint = { sentIdx: sentIdx, start: -1, end: -1 };
    };

    global.lexiWordPaintRange = function (sentIdx, start, end) {
      var last = global.__lexiWordPaint;
      if (last && last.sentIdx === sentIdx && last.start === start && last.end === end) return;
      global.__lexiWordPaint = { sentIdx: sentIdx, start: start, end: end };
      global.lexiRepaintWordHighlight();
    };

    global.lexiWordPaintClear = function () {
      global.__lexiWordPaint = null;
      if (global.CSS && global.CSS.highlights) {
        global.CSS.highlights.delete('lexi-tts-word');
      }
    };

    global.lexiRepaintWordHighlight = function () {
      if (!global.lexiWordPaintSupported()) return;
      var state = global.__lexiWordPaint;
      if (!state || state.start < 0 || state.end <= state.start) {
        global.CSS.highlights.delete('lexi-tts-word');
        return;
      }
      var hl = new Highlight();
      var count = 0;
      var spans = document.querySelectorAll('.lexi-s[data-idx="' + state.sentIdx + '"]');
      // The fragment helpers are injected by the reader into every chapter before this
      // file runs. If a chapter somehow arrives without them, fall back to one range per
      // span, which is the behaviour before fragments were partitioned.
      var fragmentAware = !!(global.lexiPartitionRange && global.lexiPaintRoot &&
        global.lexiTextNodesOf && global.lexiRangeAcrossNodes);
      var roots = [];
      var groups = [];
      for (var i = 0; i < spans.length; i++) {
        var span = spans[i];
        if (span.closest && span.closest('[data-lexi-clone^="neighbor-"]')) continue;
        if (!fragmentAware) {
          var single = global.lexiRangeWithin
            ? global.lexiRangeWithin(span, state.start, state.end, null)
            : null;
          if (single) { hl.add(single); count++; }
          continue;
        }
        // One offset stream per copy of the chapter: the live document and each
        // page-turn clone hold their own ordered fragments.
        var root = global.lexiPaintRoot(span);
        var at = roots.indexOf(root);
        if (at < 0) {
          roots.push(root);
          groups.push([]);
          at = groups.length - 1;
        }
        groups[at].push(span);
      }
      for (var g = 0; g < groups.length; g++) {
        var nodes = [];
        var spanStart = [];
        var spanLen = [];
        var offset = 0;
        for (var s = 0; s < groups[g].length; s++) {
          var textNodes = global.lexiTextNodesOf(groups[g][s]);
          var len = 0;
          for (var t = 0; t < textNodes.length; t++) {
            nodes.push(textNodes[t]);
            len += textNodes[t].textContent.length;
          }
          spanStart.push(offset);
          spanLen.push(len);
          offset += len;
        }
        if (nodes.length === 0) continue;
        var speechRange = global.lexiSpeechOffsetsForNodes
          ? global.lexiSpeechOffsetsForNodes(nodes, state.start, state.end)
          : state;
        var parts = global.lexiPartitionRange(spanLen, speechRange.start, speechRange.end);
        for (var p = 0; p < parts.length; p++) {
          var from = spanStart[parts[p].index] + parts[p].from;
          var to = spanStart[parts[p].index] + parts[p].to;
          var range = global.lexiRangeAcrossNodes(nodes, from, to);
          if (range) { hl.add(range); count++; }
        }
      }
      if (count === 0) {
        global.CSS.highlights.delete('lexi-tts-word');
        return;
      }
      global.CSS.highlights.set('lexi-tts-word', hl);
    };

    global.lexiHighlightSentence = function (idx, shouldScroll, forceJump) {
      var prev = document.querySelectorAll('.lexi-s.lexi-active');
      for (var i = 0; i < prev.length; i++) {
        prev[i].classList.remove('lexi-active');
      }
      if (idx < 0) {
        API.invalidate();
        return;
      }
      var targets = document.querySelectorAll('.lexi-s[data-idx="' + idx + '"]');
      for (var j = 0; j < targets.length; j++) {
        targets[j].classList.add('lexi-active');
      }
      API.invalidate();
      var emitFocusY = function () {
        try {
          if (targets.length > 0 && global.LexiBridge && global.LexiBridge.onActiveSentenceCenterY) {
            var r = targets[0].getBoundingClientRect();
            var vh = Math.max(1, viewportH());
            var frac = (r.top + (r.height * 0.5)) / vh;
            if (isFinite(frac)) {
              global.LexiBridge.onActiveSentenceCenterY(Math.max(0.08, Math.min(0.92, frac)));
            }
          }
        } catch (e) {}
      };
      if (shouldScroll && targets.length > 0 && !S.turn &&
          (forceJump || !S.speechFollowSuppressed)) {
        if (isVerticalScrollerActive()) {
          var vc = verticalController();
          if (vc && typeof vc.revealSentence === 'function') {
            vc.revealSentence(idx, 'instant');
          }
          setTimeout(emitFocusY, 60);
          return;
        }
        // If the spoken sentence continues onto the current page, do not
        // snap back to the column containing its first line.
        var liveTargets = document.body.querySelectorAll('.lexi-s[data-idx="' + idx + '"]');
        var onCurrent = false;
        for (var k = 0; k < liveTargets.length && !onCurrent; k++) {
          var rects = sentenceRects(liveTargets[k]);
          for (var r = 0; r < rects.length; r++) {
            if (visibleRect(rects[r])) { onCurrent = true; break; }
          }
        }
        var targetPage = liveTargets.length === 0 || (onCurrent && !forceJump) ? S.index : API.pageForElement(liveTargets[0]);
        if (targetPage !== S.index) {
          API.goToPage(targetPage, false);
        }
        setTimeout(emitFocusY, 60);
      } else {
        emitFocusY();
      }
    };
  }

  global.LexiPaged = API;

  function boot() {
    captureSourceFrame();
    installGlobals();

    try {
      if (global.__lexiPageTurnStyle) CFG.pageAnimation = String(global.__lexiPageTurnStyle);
      if (typeof global.__lexiPageTurnSpeedMs === 'number') {
        CFG.speedMs = clamp(Math.round(global.__lexiPageTurnSpeedMs), 150, 600);
      }
      if (typeof global.__lexiHorizontalMarginPx === 'number') {
        CFG.marginPx = clamp(Math.round(global.__lexiHorizontalMarginPx), 8, 64);
      }
      if (typeof global.__lexiPagedCondensePct === 'number' && isFinite(global.__lexiPagedCondensePct)) {
        CFG.condensePct = clamp(Math.round(global.__lexiPagedCondensePct), 75, 125);
      }
    } catch (e) {}

    applyModeStyles();
    bindGestures();

    // Trigger 1 of 4: Immediate mount measurement
    S.pageW = pageStep();
    API.recalc();

    // Trigger 2 of 4: 80 ms post-layout settle measurement
    setTimeout(function () {
      if (S.enabled) {
        installGlobals();
        API.recalc();
      }
    }, 80);

    // Trigger 3 of 4: Capture-phase image load listener
    document.addEventListener('load', function (ev) {
      var t = ev && ev.target;
      if (t && (t.tagName === 'IMG' || t.tagName === 'SVG' || t.tagName === 'IMAGE')) {
        // Capturing load sees copied image nodes in the turn stage and
        // hidden neighbor-measurement probes too. Neither changed the live
        // chapter geometry. In particular, creating clones must not cancel
        // the animation that created them.
        if (S.enabled && document.body && document.body.contains(t)) {
          if (!S.turn && !S.holdingChapter && !S.nativeStage && S.restoreRatio == null) S.styleAnchor = S.viewportAnchor;
          API.recalc();
        }
      }
    }, true);

    // Trigger 4 of 4: Webfonts ready measurement
    try {
      if (document.fonts && document.fonts.ready && document.fonts.ready.then) {
        document.fonts.ready.then(function () {
          if (S.enabled) {
            S.neighborLayoutDirty = true;
            if (!S.turn && !S.holdingChapter && !S.nativeStage && S.restoreRatio == null) S.styleAnchor = S.viewportAnchor;
            API.recalc();
          }
        });
      }
    } catch (e) {}

    global.addEventListener('resize', function () {
      if (S.enabled) API.recalc();
    });
    global.addEventListener('orientationchange', function () {
      if (S.enabled) setTimeout(function () { API.recalc(); }, 120);
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot, { once: true });
  } else {
    boot();
  }
})(window);
