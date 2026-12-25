/* Presentation-only reading aids. No EPUB write, no new sentence IDs. */
(function (global) {
  'use strict';
  if (global.lexiApplyReadingAidsTo) return;
  var MAX_MARKS = 24000;

  function words(text, segmenter) {
    if (segmenter) {
      return Array.from(segmenter.segment(text))
        .filter(function (part) { return part.isWordLike; })
        .map(function (part) { return { at: part.index, text: part.segment }; });
    }
    var result = [], regex;
    try { regex = new RegExp('[\\p{L}\\p{N}]+', 'gu'); }
    catch (_) { regex = /[A-Za-z0-9]+/g; }
    var match;
    while ((match = regex.exec(text)) !== null) result.push({ at: match.index, text: match[0] });
    return result;
  }
  var graphemeSegmenter = null;
  if (global.Intl && global.Intl.Segmenter) {
    try { graphemeSegmenter = new global.Intl.Segmenter(undefined,{granularity:'grapheme'}); } catch (_) {}
  }
  function prefixLength(word) {
    // Prefer full graphemes; old WebViews retain surrogate-safe code points.
    var chars = graphemeSegmenter ? Array.from(graphemeSegmenter.segment(word),function(part){return part.segment;}) : Array.from(word);
    return chars.slice(0, Math.max(1, Math.ceil(chars.length / 2))).join('').length;
  }
  function clear(root) {
    var wrappers = root.querySelectorAll('[data-lexi-reader-aid="bold"],[data-lexi-reader-aid="first"]');
    var parents = new Set();
    for (var i = wrappers.length - 1; i >= 0; i--) {
      var node = wrappers[i], parent = node.parentNode;
      if (!parent) continue;
      while (node.firstChild) parent.insertBefore(node.firstChild, node);
      parent.removeChild(node);
      parents.add(parent);
    }
    // Normalize only changed parents, preserving the publisher hierarchy.
    parents.forEach(function (parent) { if (parent.normalize) parent.normalize(); });
  }
  function apply(root, bionic, firstWord) {
    if (!root) return false;
    var doc = root.ownerDocument || document;
    var key = String(!!bionic) + ':' + String(!!firstWord);
    if (root.__lexiAidKey === key) return false;
    if (root.__lexiAidKey) clear(root);
    root.__lexiAidKey = key;
    if (!bionic && !firstWord) return true;
    var segmenter = null;
    if (global.Intl && global.Intl.Segmenter) {
      try { segmenter = new global.Intl.Segmenter(doc.documentElement && doc.documentElement.lang || undefined, {granularity:'word'}); }
      catch (_) {}
    }
    var seenParagraphs = new Set(), marks = 0;
    var spans = root.querySelectorAll('.lexi-s[data-idx]');
    for (var i = 0; i < spans.length && marks < MAX_MARKS; i++) {
      var sentence = spans[i];
      var paragraph = sentence.closest('p,li,blockquote,dd');
      var walker = doc.createTreeWalker(sentence, global.NodeFilter.SHOW_TEXT);
      var nodes = [], node;
      while ((node = walker.nextNode())) nodes.push(node);
      for (var j = 0; j < nodes.length && marks < MAX_MARKS; j++) {
        var textNode = nodes[j], parent = textNode.parentElement;
        if (!parent || parent.closest('ruby,rt,rp,a,pre,code,script,style,svg,[contenteditable="true"]')) continue;
        var text = textNode.nodeValue || '';
        if (!text.trim()) continue;
        if (!bionic && (!firstWord || !paragraph || seenParagraphs.has(paragraph))) continue;
        var list = words(text, segmenter);
        if (!list.length) continue;
        var fragment = doc.createDocumentFragment(), cursor = 0, changed = false;
        for (var k = 0; k < list.length && marks < MAX_MARKS; k++) {
          var word = list[k];
          var opening = !!(firstWord && paragraph && !seenParagraphs.has(paragraph));
          if (opening) seenParagraphs.add(paragraph);
          if (!bionic && !opening) continue;
          fragment.appendChild(doc.createTextNode(text.slice(cursor, word.at)));
          var host = fragment;
          if (opening) {
            host = doc.createElement('span');
            host.setAttribute('data-lexi-reader-aid','first');
            fragment.appendChild(host);
          }
          if (bionic) {
            var bold = doc.createElement('span'), n = prefixLength(word.text);
            bold.setAttribute('data-lexi-reader-aid','bold');
            bold.textContent = word.text.slice(0,n);
            host.appendChild(bold);
            if (n < word.text.length) host.appendChild(doc.createTextNode(word.text.slice(n)));
          } else host.appendChild(doc.createTextNode(word.text));
          cursor = word.at + word.text.length;
          changed = true;
          marks++;
        }
        if (changed) {
          if (cursor < text.length) fragment.appendChild(doc.createTextNode(text.slice(cursor)));
          textNode.parentNode.replaceChild(fragment,textNode);
        }
      }
    }
    if (marks >= MAX_MARKS && global.console) console.warn('LexiVoice: reading aid chapter safety limit reached.');
    return true;
  }
  global.lexiApplyReadingAidsTo = apply;
  global.lexiApplyReadingAids = function (bionic, firstWord) {
    global.__lexiReadingAids = { bionic: !!bionic, firstWord: !!firstWord };
    return apply(document.body, bionic, firstWord);
  };
  global.lexiReadingAidPrefixLength = prefixLength;
})(window);
