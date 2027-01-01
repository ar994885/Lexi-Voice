/* Presentation-only local box contrast. Used in both independent Flow and
   JS-clone Paged; no navigation, geometry, sentence IDs, or EPUB-file edits.
   Unknown image backgrounds are not guessed. Corrections run only when the
   document/theme/custom CSS changes, never during a swipe or animation. */
(function (global) {
  'use strict';
  if (global.lexiApplySurfaceContrast) return;

  var LIMIT = 16000, STYLE_LIMIT = 1800;
  var edits = [], lastRoot = null, lastKey = null;
  var skipped = { SCRIPT:1, STYLE:1, LINK:1, SVG:1, MATH:1, IMG:1, VIDEO:1, AUDIO:1,
    CANVAS:1, OBJECT:1, IFRAME:1, EMBED:1, INPUT:1, BUTTON:1, SELECT:1, TEXTAREA:1 };
  var white = [255,255,255,1], black = [0,0,0,1];

  function clamp(v, max) { return Math.max(0, Math.min(max, v)); }
  function channel(s) { return /%$/.test(s) ? clamp(parseFloat(s)*2.55,255) : clamp(parseFloat(s),255); }
  function alpha(s) { return s == null ? 1 : clamp(parseFloat(s) / (/%$/.test(s) ? 100 : 1), 1); }
  function parseColor(s) {
    s = String(s || '').trim().toLowerCase();
    if (s === 'transparent') return [0,0,0,0];
    if (s === 'black') return black.slice();
    if (s === 'white') return white.slice();
    var m = s.match(/^#([0-9a-f]{3,8})$/);
    if (m) {
      var h = m[1];
      if (h.length === 3 || h.length === 4) h = h.replace(/./g, function(v){ return v+v; });
      if (h.length !== 6 && h.length !== 8) return null;
      return [parseInt(h.slice(0,2),16), parseInt(h.slice(2,4),16), parseInt(h.slice(4,6),16),
        h.length === 8 ? parseInt(h.slice(6,8),16)/255 : 1];
    }
    m = s.match(/^(rgba?|hsla?)\(\s*(.*?)\s*\)$/);
    if (!m) return null;
    var parts = m[2].replace(/\s*\/\s*/g,' ').split(/[\s,]+/), a = alpha(parts[3]);
    if (parts.length < 3 || parts.length > 4) return null;
    var rgb;
    if (m[1][0] === 'r') rgb = [channel(parts[0]),channel(parts[1]),channel(parts[2]),a];
    else {
      var hue = parseFloat(parts[0]);
      if (/turn$/.test(parts[0])) hue *= 360;
      else if (/grad$/.test(parts[0])) hue *= .9;
      else if (/rad$/.test(parts[0])) hue *= 180/Math.PI;
      hue = ((hue % 360) + 360) % 360;
      var sat = clamp(parseFloat(parts[1]),100)/100, l=clamp(parseFloat(parts[2]),100)/100;
      var c = (1-Math.abs(2*l-1))*sat, x=c*(1-Math.abs((hue/60)%2-1)), v=l-c/2;
      var k = hue<60 ? [c,x,0] : hue<120 ? [x,c,0] : hue<180 ? [0,c,x]
        : hue<240 ? [0,x,c] : hue<300 ? [x,0,c] : [c,0,x];
      rgb = [(k[0]+v)*255,(k[1]+v)*255,(k[2]+v)*255,a];
    }
    return rgb.every(isFinite) ? rgb : null;
  }
  function composite(fg,bg) {
    return [fg[0]*fg[3]+bg[0]*(1-fg[3]), fg[1]*fg[3]+bg[1]*(1-fg[3]),
      fg[2]*fg[3]+bg[2]*(1-fg[3]),1];
  }
  function lum(c) {
    var v = c.slice(0,3).map(function(x) { x=x/255; return x<=.04045?x/12.92:Math.pow((x+.055)/1.055,2.4); });
    return .2126*v[0]+.7152*v[1]+.0722*v[2];
  }
  function contrast(fg,bg) {
    var a=lum(composite(fg,bg)), b=lum(bg);
    return (Math.max(a,b)+.05)/(Math.min(a,b)+.05);
  }
  function minContrast(fg, backgrounds) {
    return Math.min.apply(null, backgrounds.map(function(bg){ return contrast(fg,bg); }));
  }
  function gradientStops(image) {
    if (!/^(?:repeating-)?(?:linear|radial|conic)-gradient\(/i.test(image) || /url\s*\(/i.test(image)) return null;
    // Limit to simple single-layer gradients with known colors. Chromium
    // serializes traditional stops as rgb()/rgba(); HSL/hex are also accepted.
    var depth=0, close=-1;
    for (var i=0;i<image.length;i++) {
      if (image[i]==='(') depth++;
      else if(image[i]===')' && --depth===0) { close=i; break; }
    }
    if(close<0 || image.slice(close+1).trim()) return null;
    var tokens=image.match(/(?:rgba?|hsla?)\([^)]*\)|#[0-9a-f]{3,8}\b|\b(?:black|white|transparent)\b/gi)||[];
    var colors=tokens.map(parseColor);
    return colors.length>=2 && colors.length<=12 && colors.every(Boolean)?colors:null;
  }
  function paintedBackground(style, parents) {
    var solid=parseColor(style.backgroundColor), image=String(style.backgroundImage||'none');
    var base=solid && solid[3]>0 ? parents.map(function(bg){ return composite(solid,bg); }) : parents;
    if(image==='none') return { colors:base, known:true, painted:!!(solid && solid[3]>=.12) };
    var stops=gradientStops(image);
    if(!stops) return {colors:base,known:false,painted:false};
    var colors=[];
    stops.forEach(function(stop){ base.forEach(function(bg){ if(colors.length<144) colors.push(composite(stop,bg)); }); });
    return {colors:colors,known:true,painted:true};
  }
  function chooseForeground(fg, bgs, readerText) {
    if (minContrast(fg,bgs)>=4.5) return null;
    // Preserve the user theme foreground if it is already readable; else
    // select the highest *worst-stop* contrast rather than averaging away
    // the dark/light part of a gradient.
    if (minContrast(readerText,bgs)>=4.5) return readerText;
    var lightScore=minContrast(white,bgs), darkScore=minContrast(black,bgs);
    var best=lightScore>darkScore?white:black;
    // If no single paint can read over all stops, don't claim a guaranteed
    // 4.5:1 result or replace a better existing color with a worse one.
    return Math.max(lightScore,darkScore)>minContrast(fg,bgs)?best:null;
  }
  function hex(c) {
    return '#'+c.slice(0,3).map(function(x){return ('0'+Math.round(x).toString(16)).slice(-2);}).join('');
  }
  function isProtected(el) {
    var cl=el.classList;
    return !!(cl && (cl.contains('lexi-active') || cl.contains('lexi-user-hl'))) ||
      !!(el.hasAttribute && el.hasAttribute('data-lexi-clone')) || el.id==='lexi-turn-stage';
  }
  function cssValue(style,p) { return style.getPropertyValue(p); }
  function clear() {
    edits.forEach(function(e){
      if(e.node.style.getPropertyValue(e.prop)===e.applied && e.node.style.getPropertyPriority(e.prop)==='important') {
        if(e.value) e.node.style.setProperty(e.prop,e.value,e.priority);
        else e.node.style.removeProperty(e.prop);
      }
      if(e.marked && e.node.getAttribute('data-lexi-surface-fg')==='1') {
        if(e.oldMarker==null) e.node.removeAttribute('data-lexi-surface-fg');
        else e.node.setAttribute('data-lexi-surface-fg',e.oldMarker);
      }
    });
    edits=[];
  }
  function apply(root,cfg) {
    root=root || global.document.body;
    cfg=cfg || global.__lexiSurfaceContrastConfig || {};
    if(!root || !global.getComputedStyle) return 0;
    var custom=global.document.getElementById('lexi-user-css');
    var key=JSON.stringify(cfg)+'\n'+(custom?custom.textContent:'');
    if(root===lastRoot && key===lastKey) return edits.length;
    clear(); lastRoot=root; lastKey=key;
    if(!cfg.enabled) return 0;
    var rootBg=parseColor(cfg.background)||white, rootFg=parseColor(cfg.foreground)||black;
    var stack=[{nodes:root.children,index:0,bgs:[rootBg],local:false,known:true,withinSentence:false,originalFg:rootFg,plannedFg:rootFg}];
    var visited=0, styled=0, fixes=[];
    while(stack.length && visited<LIMIT && styled<STYLE_LIMIT) {
      var frame=stack[stack.length-1];
      if(frame.index>=frame.nodes.length) {stack.pop(); continue;}
      var el=frame.nodes[frame.index++]; visited++;
      var tag=el.tagName;
      if(!tag || skipped[tag] || isProtected(el)) continue;
      var isSentence=tag==='SPAN' && el.classList && el.classList.contains('lexi-s');
      // Generated sentence spans consume the cheap traversal budget, not the
      // computed-style budget for publisher surface containers.
      if(isSentence && !el.hasAttribute('style')) {
        if(el.children.length) stack.push({nodes:el.children,index:0,bgs:frame.bgs,local:frame.local,known:frame.known,withinSentence:true,originalFg:frame.originalFg,plannedFg:frame.plannedFg});
        continue;
      }
      if(tag==='SPAN' && !frame.local && !el.hasAttribute('style') && !el.hasAttribute('class')) {
        if(el.children.length) stack.push({nodes:el.children,index:0,bgs:frame.bgs,local:frame.local,known:frame.known,
          withinSentence:frame.withinSentence,originalFg:frame.originalFg,plannedFg:frame.plannedFg});
        continue;
      }
      var cs=global.getComputedStyle(el); styled++;
      if(!cs || cs.display==='none' || cs.visibility==='hidden') continue;
      var surface=paintedBackground(cs,frame.bgs);
      var known=surface.known && (frame.known || (parseColor(cs.backgroundColor)||black)[3]===1 &&
        parseColor(cs.backgroundColor)!=null && cs.backgroundImage==='none');
      var local=surface.painted || frame.local;
      var fg=parseColor(cs.color);
      // Account for inherited changes from an already planned parent fix:
      // a nested light card inside a dark box must not inherit white blindly.
      var plannedFg=fg || frame.plannedFg;
      if(fg && frame.originalFg && fg.every(function(v,i){return v===frame.originalFg[i];})) plannedFg=frame.plannedFg;
      if(local && known && fg) {
        // Even if the computed color equals its parent's old color, it may
        // come from an explicit publisher p/h1 rule. Never assume inheritance
        // when that color is unreadable on the known surface.
        var corrected=chooseForeground(fg,surface.colors,rootFg);
        if(!corrected && plannedFg && minContrast(plannedFg,surface.colors)<4.5) corrected=fg;
        if(corrected) {
          fixes.push({ node:el, color:hex(corrected), protectedSpan:isSentence||frame.withinSentence });
          plannedFg=corrected;
        }
      }
      if(el.children.length) stack.push({nodes:el.children,index:0,bgs:surface.colors,local:local,known:known,
        withinSentence:frame.withinSentence||isSentence,originalFg:fg,plannedFg:plannedFg});
    }
    // All style reads finish before the first paint write. Sentence descendants
    // are marked via a highlight-aware rule so a future TTS/user highlight wins.
    fixes.forEach(function(f){
      var el=f.node, prop=f.protectedSpan?'--lexi-local-foreground':'color';
      var old={node:el,prop:prop,value:cssValue(el.style,prop),priority:el.style.getPropertyPriority(prop),
        marked:f.protectedSpan,oldMarker:el.getAttribute('data-lexi-surface-fg'),applied:f.color};
      el.style.setProperty(prop,f.color,'important');
      old.applied=el.style.getPropertyValue(prop);
      if(f.protectedSpan) el.setAttribute('data-lexi-surface-fg','1');
      edits.push(old);
    });
    return edits.length;
  }
  global.lexiSurfaceContrastMath = { parseColor:parseColor, gradientStops:gradientStops,
    paintedBackground:paintedBackground,minContrast:minContrast,chooseForeground:chooseForeground };
  global.lexiApplySurfaceContrast=apply;
  apply();
})(window);
