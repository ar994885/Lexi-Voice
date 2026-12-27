/* Presentation-only R1/R2/R3 typography aids (prose indent, drop caps, hanging punctuation).
   Never modifies EPUB text nodes, sentence IDs, link targets, or disk files.
   Safe in Continuous Flow, Paged, animation clones, and neighbor probes. */
(function (global) {
  'use strict';
  if (global.lexiApplyTypographyAidsTo) return;

  var OPENING_QUOTES = Object.create(null);
  ['"', '\u201C', "'", '\u2018', '\u300C', '\u300E', '\u00AB', '\u201E', '\u2039', '\uFF02', '\uFF07']
    .forEach(function (c) { OPENING_QUOTES[c] = true; });

  var NON_PROSE_ANCESTOR_TAGS = Object.create(null);
  [
    'H1', 'H2', 'H3', 'H4', 'H5', 'H6',
    'HEADER', 'FOOTER', 'NAV', 'ASIDE', 'FIGURE', 'FIGCAPTION',
    'BLOCKQUOTE', 'PRE', 'CODE', 'KBD', 'SAMP',
    'TABLE', 'THEAD', 'TBODY', 'TFOOT', 'TR', 'TD', 'TH',
    'UL', 'OL', 'LI', 'DL', 'DT', 'DD',
    'SVG', 'MATH', 'BUTTON', 'SUMMARY', 'RUBY', 'RT', 'RP'
  ].forEach(function (t) { NON_PROSE_ANCESTOR_TAGS[t] = true; });

  var NON_PROSE_HINT_TOKENS = Object.create(null);
  [
    'heading', 'title', 'subtitle', 'subheading', 'chaptertitle', 'chaptitle',
    'chapterheading', 'chapnum', 'chapnumber', 'runninghead', 'header', 'footer',
    'caption', 'figcaption', 'imgcaption', 'credit', 'attribution',
    'footnote', 'footnotes', 'endnote', 'endnotes', 'rearnote', 'rearnotes',
    'sidenote', 'note', 'notes', 'notebody', 'annotation',
    'doc-footnote', 'doc-endnote', 'doc-rearnote', 'doc-subtitle', 'doc-epigraph',
    'doc-dedication', 'doc-colophon', 'doc-copyright', 'doc-toc',
    'epigraph', 'dedication', 'copyright', 'colophon', 'titlepage', 'halftitle',
    'toc', 'nav', 'verse', 'stanza', 'poem', 'poetry', 'signature', 'signoff',
    'byline', 'dateline', 'ornament', 'asterism', 'dinkus',
    'scenebreak', 'scene-break', 'sectionbreak', 'section-break',
    'divider', 'separator', 'fleuron',
    'center', 'centered', 'centre', 'centred', 'text-center', 'align-center',
    'align-end', 'text-right', 'align-right'
  ].forEach(function (t) { NON_PROSE_HINT_TOKENS[t] = true; });

  var DROP_CAP_CLASS_TOKENS = Object.create(null);
  [
    'dropcap', 'drop-cap', 'drop_cap', 'lettrine',
    'initial-cap', 'initialcap', 'first-letter', 'firstletter', 'cap', 'drop'
  ].forEach(function (t) { DROP_CAP_CLASS_TOKENS[t] = true; });

  var origCache = typeof WeakMap === 'function' ? new WeakMap() : null;
  var nativeProbeCache = Object.create(null);
  var firstLetterSelectorCache = { doc: null, count: -1, selectors: [] };

  function fmtPx(n) {
    return (Math.round(n * 100) / 100).toString();
  }

  function trimText(s) {
    return String(s || '').replace(/^[\s\u00A0\u200B\uFEFF]+|[\s\u00A0\u200B\uFEFF]+$/g, '');
  }

  var HAS_LETTER_OR_NUM_RE = null;
  try {
    HAS_LETTER_OR_NUM_RE = new RegExp('[\\p{L}\\p{N}]', 'u');
  } catch (_) {
    HAS_LETTER_OR_NUM_RE = /[A-Za-z0-9\u00C0-\u024F\u0370-\u1FFF\u2C00-\uD7AF\u3040-\u30FF\u4E00-\u9FFF]/;
  }

  var ORNAMENT_ONLY_RE = null;
  try {
    ORNAMENT_ONLY_RE = new RegExp('^(?:[xXoO*•·.\\-–—~_=+]\\s*){2,9}$', 'u');
  } catch (_) {
    ORNAMENT_ONLY_RE = /^(?:[xXoO*\u2022\u00B7.\-\u2013\u2014~_=+]\s*){2,9}$/;
  }

  function hasMeaningfulProseText(text) {
    var t = trimText(text);
    if (!t || !HAS_LETTER_OR_NUM_RE.test(t)) return false;
    if (ORNAMENT_ONLY_RE.test(t)) return false;
    return true;
  }

  function pushTokens(out, raw) {
    if (!raw || typeof raw !== 'string') return;
    var parts = raw.toLowerCase().trim().split(/[\s:,]+/);
    for (var i = 0; i < parts.length; i++) {
      var p = parts[i];
      if (!p) continue;
      out.push(p);
      var sub = p.split(/[^a-z0-9]+/);
      for (var j = 0; j < sub.length; j++) {
        if (sub[j] && sub[j] !== p) out.push(sub[j]);
      }
    }
  }

  function elementHintTokens(el) {
    var tokens = [];
    if (!el || !el.getAttribute) return tokens;
    pushTokens(tokens, el.getAttribute('class'));
    pushTokens(tokens, el.getAttribute('id'));
    pushTokens(tokens, el.getAttribute('role'));
    pushTokens(tokens, el.getAttribute('epub:type'));
    pushTokens(tokens, el.getAttribute('data-epub-type'));
    return tokens;
  }

  function hasHintMatch(el, dict) {
    var tokens = elementHintTokens(el);
    for (var i = 0; i < tokens.length; i++) {
      if (dict[tokens[i]]) return true;
    }
    return false;
  }

  function isInStageOrClone(el, root) {
    if (!el) return false;
    var cur = el;
    while (cur && cur !== root) {
      if (cur.id === 'lexi-turn-stage' || cur.id === 'lexi-page-turn-shadow') return true;
      if (cur.classList && cur.classList.contains('lexi-clone') && cur !== root) return true;
      cur = cur.parentNode;
    }
    return false;
  }

  function isInNonProseContainer(el, root, allowBlockquoteItself) {
    var cur = el;
    while (cur && cur !== root) {
      if (cur.nodeType === 1) {
        var tag = (cur.tagName || '').toUpperCase();
        if (NON_PROSE_ANCESTOR_TAGS[tag]) {
          if (!(allowBlockquoteItself && cur === el && tag === 'BLOCKQUOTE')) {
            return true;
          }
        }
        if (tag === 'P' && cur !== el) return true;
      }
      cur = cur.parentNode;
    }
    return false;
  }

  function hasNonProseSemanticHints(el, root) {
    var cur = el;
    while (cur && cur !== root) {
      if (cur.nodeType === 1) {
        var tag = (cur.tagName || '').toUpperCase();
        // Inspect block/section containers, never nested inline text wrappers inside prose.
        if (cur === el || tag === 'DIV' || tag === 'SECTION' || tag === 'ARTICLE' ||
            tag === 'ASIDE' || tag === 'BLOCKQUOTE' || tag === 'HEADER' ||
            tag === 'FOOTER' || tag === 'NAV' || tag === 'MAIN') {
          if (hasHintMatch(cur, NON_PROSE_HINT_TOKENS)) return true;
        }
      }
      cur = cur.parentNode;
    }
    return false;
  }

  function isIntentionalNonStartAlignment(el, origStyle) {
    var dir = String((origStyle && origStyle.direction) || el.getAttribute('dir') || 'ltr').toLowerCase();
    var align = String((origStyle && origStyle.textAlign) || '').toLowerCase();
    var inlineAlign = String((el.style && el.style.textAlign) || el.getAttribute('align') || '').toLowerCase();
    function checksNonStart(a) {
      if (!a) return false;
      if (a === 'center' || a === '-webkit-center' || a === 'moz-center' || a === 'end') return true;
      if (dir !== 'rtl' && a === 'right') return true;
      if (dir === 'rtl' && a === 'left') return true;
      return false;
    }
    return checksNonStart(align) || checksNonStart(inlineAlign);
  }

  function collectFirstLetterSelectors(doc) {
    var sheets = doc && doc.styleSheets ? doc.styleSheets : [];
    if (firstLetterSelectorCache.doc === doc && firstLetterSelectorCache.count === sheets.length) {
      return firstLetterSelectorCache.selectors;
    }
    var out = [];
    var seen = [];
    var budget = { n: 0 };

    function walkRules(list, depth) {
      if (!list || depth > 16 || budget.n > 10000) return;
      for (var i = 0; i < list.length && budget.n < 10000; i++) {
        var r = list[i];
        budget.n++;
        if (!r) continue;
        try {
          if (typeof r.selectorText === 'string' && /::?first-letter\b/i.test(r.selectorText)) {
            var style = r.style;
            var hasCapDecl = false;
            if (style) {
              var fl = style.getPropertyValue('float') || style.getPropertyValue('cssFloat') || '';
              var fs = style.getPropertyValue('font-size') || '';
              if ((fl && fl !== 'none') || /em|rem|px|pt|%/i.test(fs)) {
                hasCapDecl = true;
              }
            }
            if (hasCapDecl) {
              var parts = r.selectorText.split(',');
              for (var k = 0; k < parts.length; k++) {
                var part = parts[k].trim();
                if (!/::?first-letter\b/i.test(part)) continue;
                var baseSel = part.replace(/::?first-letter\b/gi, '').trim();
                if (baseSel && baseSel !== 'p' && baseSel !== '*' && baseSel !== 'body p') {
                  out.push(baseSel);
                }
              }
            }
          } else if (r.cssRules) {
            var match = true;
            if (typeof r.conditionText === 'string' && r.conditionText.trim()) {
              var media = r.media;
              if (media && global.matchMedia) {
                try { match = global.matchMedia(r.conditionText).matches; } catch (_) {}
              } else if (global.CSS && global.CSS.supports) {
                try { match = global.CSS.supports(r.conditionText); } catch (_) {}
              }
            }
            if (match) walkRules(r.cssRules, depth + 1);
          } else if (r.styleSheet) {
            walkSheet(r.styleSheet, depth + 1);
          }
        } catch (_) {}
      }
    }

    function walkSheet(sheet, depth) {
      if (!sheet || depth > 8 || seen.indexOf(sheet) >= 0) return;
      seen.push(sheet);
      var owner = sheet.ownerNode;
      if (owner && owner.id && /^(?:lexi-|__lexi|paged-engine)/.test(owner.id)) return;
      try {
        walkRules(sheet.cssRules, 0);
      } catch (_) {}
    }

    for (var i = 0; i < sheets.length; i++) walkSheet(sheets[i], 0);
    firstLetterSelectorCache = { doc: doc, count: sheets.length, selectors: out };
    return out;
  }

  function matchesFirstLetterRule(p, selectors) {
    if (!p || !p.matches || !selectors || !selectors.length) return false;
    for (var i = 0; i < selectors.length; i++) {
      try {
        if (p.matches(selectors[i])) return true;
      } catch (_) {}
    }
    return false;
  }

  function findLeadingInlineCap(p, origFontPx, doc) {
    function scanNode(container) {
      var children = container.childNodes;
      for (var i = 0; i < children.length; i++) {
        var child = children[i];
        if (child.nodeType === 3) {
          if (trimText(child.nodeValue).length > 0) return null;
          continue;
        }
        if (child.nodeType !== 1) continue;
        var tag = (child.tagName || '').toUpperCase();
        if (tag === 'SCRIPT' || tag === 'STYLE') continue;
        if (tag === 'IMG' || tag === 'SVG' || tag === 'RUBY' || tag === 'A' || tag === 'BR' || tag === 'HR') {
          return null;
        }
        if (child.classList && child.classList.contains('lexi-s')) {
          return scanNode(child);
        }
        if (tag === 'SPAN' || tag === 'EM' || tag === 'STRONG' || tag === 'B' || tag === 'I') {
          if (child.querySelector && child.querySelector('img, svg, ruby, rt, rp, a')) {
            return null;
          }
          var txt = trimText(child.textContent);
          var codePoints = Array.from(txt);
          if (codePoints.length < 1 || codePoints.length > 3 || /\s/.test(txt)) {
            return null;
          }
          if (!HAS_LETTER_OR_NUM_RE.test(txt)) {
            return null;
          }
          var hasToken = hasHintMatch(child, DROP_CAP_CLASS_TOKENS);
          var cs = doc.defaultView && doc.defaultView.getComputedStyle
            ? doc.defaultView.getComputedStyle(child)
            : (global.getComputedStyle ? global.getComputedStyle(child) : null);
          var fl = cs ? String(cs.cssFloat || cs.float || '').toLowerCase() : '';
          var fs = cs ? (parseFloat(cs.fontSize) || origFontPx) : origFontPx;
          var isFloatedLarge = (fl === 'left' || fl === 'right' || fl === 'inline-start') && fs >= origFontPx * 1.3;
          var isVeryLarge = fs >= origFontPx * 1.75;
          if (hasToken || isFloatedLarge || isVeryLarge) {
            return child;
          }
          return null;
        }
        return null;
      }
      return null;
    }
    return scanNode(p);
  }

  function clearAllMarkers(root) {
    var attrs = [
      'data-lexi-prose-indent',
      'data-lexi-drop-paragraph',
      'data-lexi-drop-letter',
      'data-lexi-drop-pseudo',
      'data-lexi-drop-add',
      'data-lexi-hang-native',
      'data-lexi-hang-fallback'
    ];
    for (var i = 0; i < attrs.length; i++) {
      var list = root.querySelectorAll('[' + attrs[i] + ']');
      for (var j = 0; j < list.length; j++) {
        list[j].removeAttribute(attrs[i]);
      }
    }
    var styled = root.querySelectorAll('[style]');
    for (var k = 0; k < styled.length; k++) {
      if (styled[k].style && styled[k].style.removeProperty) {
        styled[k].style.removeProperty('--lexi-hang-indent');
        styled[k].style.removeProperty('--lexi-hang-pad');
      }
    }
  }

  function clearHangOnly(root) {
    var attrs = ['data-lexi-hang-native', 'data-lexi-hang-fallback'];
    for (var i = 0; i < attrs.length; i++) {
      var list = root.querySelectorAll('[' + attrs[i] + ']');
      for (var j = 0; j < list.length; j++) {
        if (isInStageOrClone(list[j], root)) continue;
        list[j].removeAttribute(attrs[i]);
        if (list[j].style && list[j].style.removeProperty) {
          list[j].style.removeProperty('--lexi-hang-indent');
          list[j].style.removeProperty('--lexi-hang-pad');
        }
      }
    }
  }

  function snapshotOriginalMeta(root, usePublisherStyling) {
    var doc = root.ownerDocument || document;
    var themeEl = doc.getElementById ? doc.getElementById('lexi-theme-style') : null;
    var userEl = doc.getElementById ? doc.getElementById('lexi-user-css') : null;
    var prevThemeDisabled = themeEl ? !!themeEl.disabled : false;
    var prevUserDisabled = userEl ? !!userEl.disabled : false;
    var map = typeof Map === 'function' ? new Map() : null;
    var paragraphs = root.querySelectorAll('p');
    var firstLetterSelectors = usePublisherStyling ? collectFirstLetterSelectors(doc) : [];

    // Disable LexiVoice override sheets synchronously to observe untouched publisher alignment & drop caps.
    try {
      if (themeEl) themeEl.disabled = true;
      if (userEl) userEl.disabled = true;
      clearAllMarkers(root);

      for (var i = 0; i < paragraphs.length; i++) {
        var p = paragraphs[i];
        if (isInStageOrClone(p, root)) continue;
        var cs = global.getComputedStyle ? global.getComputedStyle(p) : null;
        var textAlign = cs ? String(cs.textAlign || '').toLowerCase() : '';
        var direction = cs ? String(cs.direction || '').toLowerCase() : 'ltr';
        var pFontPx = cs ? (parseFloat(cs.fontSize) || 16) : 16;

        var dropKind = null;
        var letterEl = null;
        if (!isInNonProseContainer(p, root, false) && !hasNonProseSemanticHints(p, root)) {
          letterEl = findLeadingInlineCap(p, pFontPx, doc);
          if (letterEl) {
            dropKind = 'letter';
          } else {
            var pseudoDetected = false;
            try {
              var flCs = global.getComputedStyle ? global.getComputedStyle(p, '::first-letter') : null;
              if (flCs) {
                var flFloat = String(flCs.cssFloat || flCs.float || '').toLowerCase();
                var flPx = parseFloat(flCs.fontSize) || pFontPx;
                if ((flFloat === 'left' || flFloat === 'right' || flFloat === 'inline-start') || flPx >= pFontPx * 1.45) {
                  pseudoDetected = true;
                }
              }
            } catch (_) {}
            if (!pseudoDetected && matchesFirstLetterRule(p, firstLetterSelectors)) {
              pseudoDetected = true;
            }
            if (pseudoDetected) dropKind = 'pseudo';
          }
        }

        var meta = {
          textAlign: textAlign,
          direction: direction,
          hasDropCap: dropKind !== null,
          dropKind: dropKind,
          letterEl: letterEl
        };
        if (map) map.set(p, meta);
      }
    } finally {
      if (themeEl) themeEl.disabled = prevThemeDisabled;
      if (userEl) userEl.disabled = prevUserDisabled;
    }

    return { usePublisherStyling: !!usePublisherStyling, map: map };
  }

  function getOriginalMetaMap(root, usePublisherStyling) {
    if (origCache) {
      var cached = origCache.get(root);
      if (cached && cached.usePublisherStyling === !!usePublisherStyling) {
        return cached.map;
      }
      var fresh = snapshotOriginalMeta(root, usePublisherStyling);
      origCache.set(root, fresh);
      return fresh.map;
    }
    return snapshotOriginalMeta(root, usePublisherStyling).map;
  }

  function isProseParagraphEligible(p, origMeta, root) {
    if (!p || p.nodeType !== 1) return false;
    if (isInStageOrClone(p, root)) return false;
    if (isInNonProseContainer(p, root, false)) return false;
    if (hasNonProseSemanticHints(p, root)) return false;
    if (!hasMeaningfulProseText(p.textContent)) return false;
    if (isIntentionalNonStartAlignment(p, origMeta)) return false;
    return true;
  }

  function canAddChapterDropCap(p) {
    var cur = p.firstChild;
    while (cur) {
      if (cur.nodeType === 3) {
        var t = trimText(cur.nodeValue);
        if (t.length > 0) {
          var chars = Array.from(t);
          for (var i = 0; i < Math.min(chars.length, 3); i++) {
            if (HAS_LETTER_OR_NUM_RE.test(chars[i])) return true;
            if (!OPENING_QUOTES[chars[i]]) return false;
          }
          return false;
        }
      } else if (cur.nodeType === 1) {
        var tag = (cur.tagName || '').toUpperCase();
        if (tag === 'IMG' || tag === 'SVG' || tag === 'RUBY' || tag === 'HR' || tag === 'BR') return false;
        if (cur.querySelector && cur.querySelector('img, svg, ruby')) {
          var leadTxt = trimText(cur.textContent);
          if (!leadTxt) return false;
        }
        return hasMeaningfulProseText(cur.textContent);
      }
      cur = cur.nextSibling;
    }
    return false;
  }

  function findOpeningQuote(el, doc) {
    if (!el || !doc || typeof doc.createTreeWalker !== 'function') return null;
    var walker = doc.createTreeWalker(el, global.NodeFilter ? global.NodeFilter.SHOW_TEXT : 4);
    var node;
    while ((node = walker.nextNode())) {
      var parent = node.parentElement;
      if (parent && parent.closest && parent.closest('script, style, svg, rt, rp, [aria-hidden="true"]')) {
        continue;
      }
      var raw = node.nodeValue || '';
      var len = raw.length;
      for (var i = 0; i < len; i++) {
        var code = raw.charCodeAt(i);
        if (code === 32 || code === 9 || code === 10 || code === 13 || code === 160 || code === 8203 || code === 65279) {
          continue;
        }
        var cp = raw.codePointAt ? raw.codePointAt(i) : code;
        var ch = String.fromCodePoint ? String.fromCodePoint(cp) : raw.charAt(i);
        // Check whether a visible standalone media/break preceded this text node inside `el`.
        var media = el.querySelector && el.querySelector('img, svg, hr');
        if (media && node.compareDocumentPosition && (media.compareDocumentPosition(node) & 4)) {
          return null;
        }
        if (OPENING_QUOTES[ch]) {
          return { node: node, offset: i, char: ch, length: ch.length };
        }
        return null;
      }
    }
    return null;
  }

  function isLinkOnlyBlock(el) {
    var links = el.querySelectorAll ? el.querySelectorAll('a') : [];
    if (!links || !links.length) return false;
    var allText = trimText(el.textContent);
    if (!allText) return false;
    var linkTextLen = 0;
    for (var i = 0; i < links.length; i++) {
      linkTextLen += trimText(links[i].textContent).length;
    }
    return linkTextLen >= allText.length;
  }

  function isNativeHangingSupported(doc, fontFamily) {
    if (typeof global.__lexiForceNativeHangingPunctuation === 'boolean') {
      return global.__lexiForceNativeHangingPunctuation;
    }
    var key = String(fontFamily || '');
    if (key in nativeProbeCache) return nativeProbeCache[key];

    var supported = false;
    if (global.CSS && typeof global.CSS.supports === 'function' &&
        (global.CSS.supports('hanging-punctuation', 'first allow-end last') ||
         global.CSS.supports('hanging-punctuation', 'first last') ||
         global.CSS.supports('hanging-punctuation', 'first'))) {
      var probe = null;
      try {
        if (doc.body && typeof doc.createRange === 'function') {
          probe = doc.createElement('div');
          probe.id = '__lexi_hang_probe';
          probe.style.cssText = 'position:fixed;left:-9999px;top:0;width:300px;visibility:hidden;pointer-events:none;margin:0;padding:0;font-family:' + (fontFamily || 'inherit') + ';';
          var pHang = doc.createElement('p');
          pHang.style.cssText = 'margin:0;padding:0 0 0 32px;text-indent:0;hanging-punctuation:first allow-end last;';
          pHang.textContent = '\u201CHello';
          var pBase = doc.createElement('p');
          pBase.style.cssText = 'margin:0;padding:0 0 0 32px;text-indent:0;hanging-punctuation:none;';
          pBase.textContent = 'Hello';
          probe.appendChild(pHang);
          probe.appendChild(pBase);
          doc.documentElement.appendChild(probe);

          var rQ = doc.createRange();
          rQ.setStart(pHang.firstChild, 0);
          rQ.setEnd(pHang.firstChild, 1);
          var rectQ = rQ.getBoundingClientRect();

          var rH1 = doc.createRange();
          rH1.setStart(pHang.firstChild, 1);
          rH1.setEnd(pHang.firstChild, 2);
          var rectH1 = rH1.getBoundingClientRect();

          var rH2 = doc.createRange();
          rH2.setStart(pBase.firstChild, 0);
          rH2.setEnd(pBase.firstChild, 1);
          var rectH2 = rH2.getBoundingClientRect();

          if (rectQ && rectH1 && rectH2 && rectQ.width > 0 &&
              rectQ.left < rectH2.left - 0.5 &&
              Math.abs(rectH1.left - rectH2.left) < Math.max(2, rectQ.width * 0.45)) {
            supported = true;
          }
        }
      } catch (_) {
        supported = false;
      } finally {
        if (probe && probe.parentNode) probe.parentNode.removeChild(probe);
      }
    }
    nativeProbeCache[key] = supported;
    return supported;
  }

  function defaultQuoteAdvanceEm(ch) {
    if (ch === '\u300C' || ch === '\u300E' || ch === '\uFF02' || ch === '\uFF07') return 0.9;
    if (ch === '\u00AB' || ch === '\u201E') return 0.52;
    if (ch === "'" || ch === '\u2018' || ch === '\u2039') return 0.3;
    if (ch === '"') return 0.38;
    return 0.44;
  }

  function measureQuoteWidthLayoutPx(doc, quoteMatch, emPx, condenseScale) {
    var measured = 0;
    try {
      if (doc && typeof doc.createRange === 'function') {
        var r = doc.createRange();
        r.setStart(quoteMatch.node, quoteMatch.offset);
        r.setEnd(quoteMatch.node, quoteMatch.offset + quoteMatch.length);
        var rect = r.getBoundingClientRect();
        if (rect && rect.width > 0 && isFinite(rect.width)) {
          measured = rect.width / (condenseScale > 0 ? condenseScale : 1);
        }
      }
    } catch (_) {}
    if (!(measured > 0)) {
      measured = emPx * defaultQuoteAdvanceEm(quoteMatch.char);
    }
    return Math.max(emPx * 0.18, Math.min(emPx * 0.95, measured));
  }

  function computeAvailableStartGutterLayoutPx(el, cs, dir, root, condenseScale) {
    var propPadStart = dir === 'rtl' ? 'paddingRight' : 'paddingLeft';
    var propMarStart = dir === 'rtl' ? 'marginRight' : 'marginLeft';
    var scale = condenseScale > 0 ? condenseScale : 1;

    // Element + ancestor margins/padding inside root (all in root's layout units).
    var gutter = 0;
    var cur = el;
    while (cur && cur !== root && cur.nodeType === 1) {
      var curCs = cur === el ? cs : (global.getComputedStyle ? global.getComputedStyle(cur) : null);
      if (curCs) {
        gutter += (parseFloat(curCs[propMarStart]) || 0) + (cur === el ? (parseFloat(curCs[propPadStart]) || 0) : (parseFloat(curCs[propPadStart]) || 0));
      }
      cur = cur.parentNode;
    }

    // Root/viewport leading margin.
    if (global.__lexiPagedMode && global.LexiPaged && typeof global.LexiPaged.layoutGeometry === 'function') {
      try {
        var g = global.LexiPaged.getState ? global.LexiPaged.getState() : null;
        var marginStart = dir === 'rtl' ? (global.__lexiPagedMarginRightPx || 0) : (global.__lexiPagedMarginLeftPx || 0);
        if (marginStart > 0) {
          gutter += marginStart / scale;
        } else if (root && global.getComputedStyle) {
          var rCsPaged = global.getComputedStyle(root);
          gutter += (parseFloat(rCsPaged[propPadStart]) || 0);
        }
      } catch (_) {}
    } else if (root && global.getComputedStyle) {
      var rCs = global.getComputedStyle(root);
      var bodyPad = (parseFloat(rCs[propPadStart]) || 0) + (parseFloat(rCs[propMarStart]) || 0);
      gutter += bodyPad / scale;
    }
    return Math.max(0, gutter - 1);
  }

  function applyTypographyAidsTo(root, cfg) {
    if (!root || !root.querySelectorAll) return false;
    var config = cfg || global.__lexiTypographyConfig || {};
    var doc = root.ownerDocument || document;
    var dropMode = config.dropCapMode || 'ORIGINAL';
    var usePub = config.usePublisherStyling !== false;
    var indentEm = typeof config.indentEm === 'number' && isFinite(config.indentEm) ? config.indentEm : null;
    var hangOn = !!config.hangingPunctuation;
    var condensePct = typeof config.condensePct === 'number' && isFinite(config.condensePct)
      ? Math.max(75, Math.min(125, config.condensePct)) : 100;
    var condenseScale = condensePct / 100;

    // 1. Snapshot untouched publisher metadata before applying R1/R2/R3 markers.
    var origMap = getOriginalMetaMap(root, usePub);

    // Clear all R1/R2/R3 markers cleanly before re-evaluating.
    clearAllMarkers(root);

    var paragraphs = root.querySelectorAll('p');
    var activeDropParagraphs = typeof Set === 'function' ? new Set() : null;
    var addCapApplied = false;

    // 2. R2 Drop caps
    for (var i = 0; i < paragraphs.length; i++) {
      var p = paragraphs[i];
      if (isInStageOrClone(p, root)) continue;
      var meta = origMap ? origMap.get(p) : null;
      var hasPubCap = !!(meta && meta.hasDropCap);

      if (hasPubCap) {
        if (dropMode === 'CLAMP') {
          p.setAttribute('data-lexi-drop-paragraph', '1');
          if (meta.dropKind === 'letter' && meta.letterEl) {
            meta.letterEl.setAttribute('data-lexi-drop-letter', '1');
          } else {
            p.setAttribute('data-lexi-drop-pseudo', '1');
          }
          if (activeDropParagraphs) activeDropParagraphs.add(p);
        } else if (dropMode === 'OFF') {
          if (meta.dropKind === 'letter' && meta.letterEl) {
            meta.letterEl.setAttribute('data-lexi-drop-letter', '1');
          } else {
            p.setAttribute('data-lexi-drop-pseudo', '1');
          }
        } else {
          // ORIGINAL or ADD (do not stack second cap on an existing publisher drop cap)
          if (activeDropParagraphs) activeDropParagraphs.add(p);
        }
      } else if (dropMode === 'ADD' && !addCapApplied) {
        if (isProseParagraphEligible(p, meta, root) && canAddChapterDropCap(p)) {
          p.setAttribute('data-lexi-drop-add', '1');
          if (activeDropParagraphs) activeDropParagraphs.add(p);
          addCapApplied = true;
        }
      }
    }

    // 3. R1 First-line indent (running prose only)
    if (indentEm !== null) {
      for (var j = 0; j < paragraphs.length; j++) {
        var pIndent = paragraphs[j];
        if (activeDropParagraphs && activeDropParagraphs.has(pIndent)) continue;
        var pMeta = origMap ? origMap.get(pIndent) : null;
        if (isProseParagraphEligible(pIndent, pMeta, root)) {
          pIndent.setAttribute('data-lexi-prose-indent', '1');
        }
      }
    }

    // 4. R3 Hanging punctuation (evaluated AFTER R1/R2 so base indent & active caps are exact)
    if (hangOn) {
      clearHangOnly(root);
      var candidates = root.querySelectorAll('p, blockquote');
      var bodyFont = global.getComputedStyle && root ? (global.getComputedStyle(root).fontFamily || '') : '';
      var nativeOk = isNativeHangingSupported(doc, bodyFont);

      for (var k = 0; k < candidates.length; k++) {
        var el = candidates[k];
        if (isInStageOrClone(el, root)) continue;
        var tag = (el.tagName || '').toUpperCase();
        var allowBq = tag === 'BLOCKQUOTE';
        if (isInNonProseContainer(el, root, allowBq)) continue;
        if (hasNonProseSemanticHints(el, root)) continue;
        if (activeDropParagraphs && activeDropParagraphs.has(el)) continue;
        if (!hasMeaningfulProseText(el.textContent)) continue;
        if (isLinkOnlyBlock(el)) continue;

        var cMeta = origMap ? origMap.get(el) : null;
        var cs = global.getComputedStyle ? global.getComputedStyle(el) : null;
        if (isIntentionalNonStartAlignment(el, cMeta || cs)) continue;

        var quote = findOpeningQuote(el, doc);
        if (!quote) continue;

        if (nativeOk) {
          el.setAttribute('data-lexi-hang-native', '1');
        } else {
          var dir = String((cs && cs.direction) || (cMeta && cMeta.direction) || el.getAttribute('dir') || 'ltr').toLowerCase();
          var emPx = cs ? (parseFloat(cs.fontSize) || 16) : 16;
          var baseIndentPx = cs ? (parseFloat(cs.textIndent) || 0) : 0;
          var baseStartPaddingPx = cs ? (parseFloat(dir === 'rtl' ? cs.paddingRight : cs.paddingLeft) || 0) : 0;
          var quoteWidthPx = measureQuoteWidthLayoutPx(doc, quote, emPx, condenseScale);
          var availableStartGutterPx = computeAvailableStartGutterLayoutPx(el, cs, dir, root, condenseScale);
          var desiredIndent = baseIndentPx - quoteWidthPx;
          var paddingExtra = Math.max(0, -availableStartGutterPx - desiredIndent);

          el.setAttribute('data-lexi-hang-fallback', '1');
          el.style.setProperty('--lexi-hang-indent', fmtPx(desiredIndent) + 'px');
          el.style.setProperty('--lexi-hang-pad', fmtPx(baseStartPaddingPx + paddingExtra) + 'px');
        }
      }
    }

    return true;
  }

  global.lexiApplyTypographyAidsTo = applyTypographyAidsTo;
  global.lexiApplyTypographyAids = function (root, cfg) {
    if (cfg) global.__lexiTypographyConfig = cfg;
    return applyTypographyAidsTo(root || document.body, cfg || global.__lexiTypographyConfig);
  };
  global.lexiIsNativeHangingSupported = function (fontFamily) {
    return isNativeHangingSupported(document, fontFamily || '');
  };
})(window);
