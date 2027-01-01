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
  function fixture(initialBody = {}) {
    const sandbox = makeContext();
    const doc = sandbox.document;
    const handlers = new Map();
    const frames = new Map();
    let clock = 0;
    let frameId = 0;
    const timers = [];
    const byId = new Map();
    const created = [];
    function enhance(el) {
      const props = {}, priorities = {};
      const classes = new Set();
      el.classList = {add:n=>classes.add(n), remove:n=>classes.delete(n), contains:n=>classes.has(n)};
      el.style = {
        setProperty(n,v,priority='') { props[n]=v; priorities[n]=priority; },
        getPropertyValue(n) { return props[n] || ''; },
        getPropertyPriority(n) { return priorities[n] || ''; },
        removeProperty(n) { delete props[n]; delete priorities[n]; }
      };
      el.appendChild = child => { child.parentNode = el; if (child && child.id) byId.set(child.id, child);
        if (el.fixtureImages && child.tagName==='IMG') el.fixtureImages.push(child);
      };
      el.insertBefore = child => { child.parentNode = el; if (child && child.id) byId.set(child.id, child); };
      el.removeChild = child => { child.parentNode = null; if (child && child.id) byId.delete(child.id); };
      el.contains = child => child.live === true;
      return el;
    }
    doc.getElementById = id => byId.get(id) || null;
    const create = doc.createElement;
    doc.createElement = tag => {
      const el = enhance(create()); el.tagName = tag.toUpperCase();
      if (el.tagName==='BODY') {
        el.fixtureImages=[]; el.scrollWidth=doc.body.scrollWidth;
        el.querySelectorAll=selector=>selector==='img'?el.fixtureImages:[];
      }
      created.push(el); return el;
    };
    enhance(doc.body);
    doc.body.className = initialBody.className || '';
    for(const [prop,value,priority] of initialBody.inline || []) doc.body.style.setProperty(prop,value,priority);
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
    let committedTurns = 0;
    const boundaryTurns = [], boundarySequences = [], unavailable = [];
    const liveLinks = [], liveMedia = [], wideBlocks = [];
    let mediaQueries = 0;
    const liveSentences = [];
    const mediaSelector = 'marquee,canvas,video,audio,iframe,object,embed,svg,math,picture,img,input,select,textarea,details,[contenteditable]';
    function selectSentences(selector) {
      if (selector === 'a[href]') return liveLinks;
      if (selector === mediaSelector) { mediaQueries++; return liveMedia; }
      if (selector.startsWith('div,section,article')) return wideBlocks;
      const id = selector.match(/data-idx="(\d+)"/);
      if (id) return liveSentences.filter(node => node.getAttribute('data-idx') === id[1]);
      if (selector === '.lexi-s[data-idx]') return liveSentences;
      return [];
    }
    // Minimal DOMParser for these explicit synthetic fixture tags. Real
    // parser/layout behavior is tested separately by the browser harness.
    sandbox.DOMParser = class {
      parseFromString(html) {
        function elementFromTag(tag) {
          const attrs = new Map();
          const opening = html.match(new RegExp('<'+tag+'\\b[^>]*>','i'))?.[0] || '';
          for (const m of opening.matchAll(/([\w:-]+)="([^"]*)"/g)) attrs.set(m[1],m[2]);
          return {className:attrs.get('class') || '',getAttribute:k=>attrs.get(k) || null};
        }
        const body = elementFromTag('body');
        body.innerHTML = html.match(/<body\b[^>]*>([\s\S]*?)<\/body>/i)?.[1] || '';
        body.querySelector = () => /<(?:img|svg|picture|video|audio|canvas|object|iframe|embed|math|marquee|input|select|textarea|details|table)\b|style="[^"]*(?:animation|position|min-width|writing-mode)/i.test(body.innerHTML) ? {} : null;
        const styles = [...html.matchAll(/<style>([\s\S]*?)<\/style>/gi)].map(m=>({tagName:'STYLE',getAttribute:()=>null,textContent:m[1]}));
        return {body, documentElement:elementFromTag('html'),head:{querySelectorAll:()=>styles}};
      }
    };
    doc.body.getBoundingClientRect = () => ({left:-sandbox.LexiPaged?.getState()?.page*400||0,right:400,top:0,bottom:800});
    sandbox.getComputedStyle = node => ({columnWidth:'360px',columnGap:'40px',backgroundColor:'rgb(0,0,0)',
      minWidth:node.compatMinWidth || '0px', writingMode:node.writingMode || 'horizontal-tb', direction:node.direction || 'ltr'});
    doc.body.querySelectorAll = selectSentences;
    doc.querySelectorAll = selectSentences;
    const benchmarkResults = [];
    doc.head.querySelector = selector => selector === 'meta[name="lexi-chapter-load"]'
      ? {getAttribute: () => '123'} : null;
    sandbox.LexiBridge = {
      onPagedPositionChanged(page,total,ratio,visible,token) { positions.push({page,total,ratio,visible,token}); },
      onPageStateChanged(page,total) { positions.push({page,total,ratio:total <= 1 ? 0 : page/(total-1),token:null}); },
      onPageBoundaryReached(direction) { boundaryTurns.push(direction); },
      onChapterBoundaryRequested(direction,sequence) { boundaryTurns.push(direction); boundarySequences.push(sequence); },
      onUserPageNavigation() { manualEvents++; },
      onPageTurnCommitted() { committedTurns++; },
      onBenchmarkTurnResult(payload) { benchmarkResults.push(JSON.parse(payload)); },
      onPageAnimationUnavailable(style,reason,token) { unavailable.push({style,reason,token}); }
    };
    vm.runInContext(engine,vm.createContext(sandbox));
    // Let the engine's initial deferred measure finish.
    while (timers.length) timers.shift()();
    return {api:sandbox.LexiPaged, doc, positions, created, boundaryTurns, boundarySequences, unavailable, benchmarkResults,
      addLink(text) {
        const attrs = new Map([['href','chapter.xhtml']]);
        const link = {textContent:text, getAttribute:k=>attrs.get(k) ?? null,
          setAttribute:(k,v)=>attrs.set(k,v), hasAttribute:k=>attrs.has(k), removeAttribute:k=>attrs.delete(k)};
        liveLinks.push(link);
        return link;
      },
      get mediaQueries() { return mediaQueries; },
      addMarquee(page) {
        liveMedia.push({getBoundingClientRect:()=> {
          const x=page*400 - sandbox.LexiPaged.getState().page*400 + 20;
          return {left:x,right:x+200,top:100,bottom:140};
        }});
      },
      addStillImage({src='img/profile.png', loaded=true, differentClone=false, page=0}={}) {
        function createImage(cloned=false) {
          const el=enhance(create());
          el.tagName='IMG';el.live=!cloned;el.complete=loaded;el.naturalWidth=72;el.naturalHeight=109;
          el.src=el.currentSrc=src;el.getAttribute=k=>k==='src'?src:null;
          el.getAnimations=()=>[];
          el.getBoundingClientRect=()=>{
            const x=(page-sandbox.LexiPaged.getState().page)*400+20+(cloned&&differentClone?15:0);
            return {left:x,right:x+100,top:100,bottom:210};
          };
          el.cloneNode=()=>createImage(true);
          return el;
        }
        const img=createImage();liveMedia.push(img);doc.body.childNodes.push(img);
      },
      addWideBlock(repairable = true) {
        const el=enhance(create());
        el.compatMinWidth='620px';
        el.style.setProperty('min-width','620px','important');
        el.getClientRects = () => {
          const width = repairable && el.style.getPropertyValue('min-width') === '0px' ? 360 : 620;
          return [{left:20,right:20+width,top:10,bottom:30}];
        };
        wideBlocks.push(el);
        return el;
      },
      addRule(selector, props = {}, matches = true) {
        const previous = doc.querySelector;
        doc.querySelector = q => q===selector && matches ? {} : previous(q);
        doc.styleSheets = [{ownerNode:{id:'publisher'},cssRules:[{selectorText:selector,style:{getPropertyValue:k=>props[k] || ''}}]}];
      },
      get manualEvents() { return manualEvents; }, get committedTurns() { return committedTurns; },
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

  // Chapter-boundary benchmark is a real production route request, not a
  // same-document commit; the destination is loaded and verified natively.
  {
    for (const style of ['NONE','CURL_SHADOW','COVER','FADE','SHIFT','SLIDE']) {
      const f=fixture();
      f.api.configure({pageAnimation:style,speedMs:300});
      f.api.setChapters({hasPrev:false,hasNext:false});
      f.api.goToPage(1,false);
      let st=f.api.getState();
      if(f.api.benchmarkBoundaryFlip('interior',1,style,'123',st.layoutRevision)!=='NOT_AT_BOUNDARY')
        fail('chapter benchmark interior fence '+style);
      else pass('chapter benchmark interior fence '+style);
      f.api.goToPage(st.total-1,false); st=f.api.getState();
      if(f.api.benchmarkBoundaryFlip('no-next',1,style,'123',st.layoutRevision)!=='NO_NEIGHBOR'||
         f.api.benchmarkBoundaryFlip('stale',1,style,'999',st.layoutRevision)!=='STALE_DOCUMENT'||
         f.api.benchmarkBoundaryFlip('stale-rev',1,style,'123',st.layoutRevision+1)!=='STALE_DOCUMENT')
        fail('chapter benchmark edge/token fence '+style);
      else pass('chapter benchmark edge/token fence '+style);
      f.api.setChapters({hasPrev:true,hasNext:true}); st=f.api.getState();
      const accepted=f.api.benchmarkBoundaryFlip('next-'+style,1,style,'123',st.layoutRevision);f.finish();
      const result=f.benchmarkResults.at(-1);
      if(accepted==='ACCEPTED'&&result?.boundaryRequested===true&&result.direction===1&&
         result.id==='next-'+style&&result.token==='123'&&result.from===st.total-1&&
         result.targetKind==='next-chapter'&&result.holdSequence===f.boundarySequences[0]&&
         result.renderer.selected===style&&result.renderer.effective==='NONE'&&
         result.committed===undefined&&f.boundaryTurns[0]===1&&f.api.getState().page===st.total-1)
        pass('chapter benchmark real next request with truthful cold style '+style);
      else fail('chapter benchmark misreported next request '+style);
      // Fresh source fixture: acknowledge/hold is stateful and cannot be
      // replaced by a benchmark's direct page-positioning setup.
      const b=fixture(); b.api.configure({pageAnimation:style,speedMs:300});
      b.api.setChapters({hasPrev:true,hasNext:true});
      const start=b.api.getState();
      b.api.benchmarkBoundaryFlip('prev-'+style,-1,style,'123',start.layoutRevision);b.finish();
      const prev=b.benchmarkResults.at(-1);
      if(prev?.boundaryRequested&&prev.direction===-1&&prev.from===0&&
         prev.targetKind==='prev-chapter'&&prev.holdSequence===b.boundarySequences[0]&&
         b.boundaryTurns[0]===-1&&b.api.getState().page===0)
        pass('chapter benchmark real prev boundary request '+style);
      else fail('chapter benchmark prev boundary request '+style);
    }
  }
  {
    const f=fixture();
    f.api.configure({pageAnimation:'CURL_SHADOW',speedMs:300});
    f.api.setChapters({hasPrev:true,hasNext:true});
    f.api.setNeighbor('prev','<html><body><p>Plain previous</p></body></html>','https://example.invalid/');
    const neighbor=f.api.benchmarkNeighborState(-1), st=f.api.getState();
    const accepted=f.api.benchmarkBoundaryFlip('prepared',-1,'CURL_SHADOW','123',st.layoutRevision);
    if(!neighbor.available || !neighbor.cloneSafe || accepted!=='ACCEPTED'|| f.benchmarkResults.length)
      fail('chapter benchmark prepared request must wait for real Curl completion');
    else pass('chapter benchmark prepared request waits for real Curl completion');
    f.finish();
    const result=f.benchmarkResults.at(-1);
    if(result?.id==='prepared'&&result.boundaryRequested&&result.renderer.effective==='CURL_SHADOW'&&
       result.renderer.backend==='JS_PAGE_CLONES'&&result.committed===undefined)
      pass('chapter benchmark prepared neighbor preserves actual selected animation');
    else fail('chapter benchmark prepared animation mislabeled');
  }
  // Exercise the real production flip and commit path through the benchmark
  // entry point. Do not treat accept as completion or a fallback as a match.
  {
    const f = fixture();
    for (const style of ['NONE', 'CURL_SHADOW', 'COVER', 'FADE', 'SHIFT', 'SLIDE']) {
      f.api.configure({pageAnimation:style, speedMs:300});
      let st=f.api.getState(), count=f.benchmarkResults.length;
      if(f.api.benchmarkFlip('stale',1,style,'999',st.layoutRevision)!=='STALE_DOCUMENT'||
         f.api.benchmarkFlip('bad-rev',1,style,'123',st.layoutRevision+1)!=='STALE_DOCUMENT'||
         f.api.benchmarkFlip('edge',-1,style,'123',st.layoutRevision)!=='NO_INTERIOR_PAGE')
        fail('benchmark token/revision/boundary fences '+style);
      else pass('benchmark token/revision/boundary fences '+style);
      let accept=f.api.benchmarkFlip(style+'-forward',1,style,'123',st.layoutRevision);
      if(accept!=='ACCEPTED') fail('benchmark dispatch '+style);
      if(style!=='NONE'&&f.benchmarkResults.length!==count)fail('benchmark early animated completion '+style);
      f.finish();
      let result=f.benchmarkResults.at(-1);
      if(f.benchmarkResults.length===count+1&&result?.committed&&result.id===style+'-forward'&&
         result.page===1&&result.from===0&&result.token==='123'&&result.renderer.effective===style&&
         result.renderer.backend===(style==='NONE'?'JS_INSTANT':'JS_PAGE_CLONES'))
        pass('benchmark actual forward commit/style/backend '+style);
      else fail('benchmark forward result '+style);
      st=f.api.getState();
      f.api.benchmarkFlip(style+'-back',-1,style,'123',st.layoutRevision);f.finish();
      result=f.benchmarkResults.at(-1);
      if(result?.committed&&result.id===style+'-back'&&result.page===0&&result.from===1)
        pass('benchmark actual backward commit '+style);
      else fail('benchmark reverse result '+style);
    }
  }
  {
    const f=fixture(); f.addMarquee(1); f.api.recalc(0);f.api.configure({pageAnimation:'CURL_SHADOW'});
    f.api.benchmarkFlip('fallback',1,'CURL_SHADOW','123',f.api.getState().layoutRevision); f.finish();
    const result=f.benchmarkResults.at(-1);
    if(result?.committed&&result.renderer.selected==='CURL_SHADOW'&&result.renderer.effective==='NONE'&&
       result.renderer.backend==='JS_INSTANT'&&result.renderer.reason)
      pass('benchmark reports real moved page but explicit unsupported Curl fallback');
    else fail('benchmark hides fallback');
  }

  {
    const f = fixture(), columns = [1];
    f.addSentence(42, columns);
    f.api.goToPage(1, false);
    // Simulate the same sentence moving a column as toolbar geometry changes.
    columns[0] = 2;
    f.doc.documentElement.clientHeight = 620;
    f.api.recalc();
    const shrunk = f.api.getState().page;
    columns[0] = 1;
    f.doc.documentElement.clientHeight = 800;
    f.api.recalc();
    const grown = f.api.getState().page;
    f.api.goToPage(3, false);
    if (shrunk === 2 && grown === 1 && f.api.getState().page === 3)
      pass('viewport height change retains committed visible fragment and explicit turn still wins');
    else fail('viewport resize lost visible fragment');
  }

  {
    const f=fixture();
    const config={marginPx:20,marginLeftPx:12,marginRightPx:36,marginTopPx:20,marginBottomPx:40,wideSpread:true};
    const narrow=f.api.layoutGeometry(390,700,config);
    const wide=f.api.layoutGeometry(801,600,config);
    const legacy=f.api.layoutGeometry(390,700,{marginPx:20});
    if(narrow.columns===1 && narrow.columnWidth+narrow.gap===390 && wide.columns===2 &&
       2*(wide.columnWidth+wide.gap)===801 && wide.gap===48 && wide.left===12 && wide.right===36 &&
       wide.top===20 && wide.bottom===40 && legacy.gap===40 && legacy.top===14 && legacy.bottom===14)
      pass('asymmetric margins and optional wide spread retain exact viewport turn distance');
    else fail('spread geometry drifts or changed default margins');

    // Universal Paged Condense geometry invariants (75%, 100%, 125%, wide spread, media counter-scale, curl mirror)
    const c75 = f.api.layoutGeometry(390, 700, { ...config, condensePct: 75 });
    const c100 = f.api.layoutGeometry(390, 700, { ...config, condensePct: 100 });
    const c125 = f.api.layoutGeometry(801, 600, { ...config, condensePct: 125 });
    if (c75.condensePct === 75 && Math.abs(c75.condenseScale - 0.75) < 1e-9 &&
        Math.abs(c75.layoutWidth * c75.condenseScale - 390) < 1e-6 &&
        Math.abs((c75.layoutColumnWidth + c75.layoutGap) * c75.condenseScale - 390) < 1e-6 &&
        c100.condenseScale === 1 && c100.layoutWidth === 390 &&
        c125.columns === 2 && Math.abs(c125.condenseScale - 1.25) < 1e-9 &&
        Math.abs(2 * (c125.layoutColumnWidth + c125.layoutGap) * c125.condenseScale - 801) < 1e-6) {
      pass('paged condense inverse layout geometry preserves exact visual viewport and spread widths');
    } else {
      fail('paged condense inverse layout geometry drifted');
    }
    const f2 = fixture();
    f2.api.configure({ condensePct: 75, pageAnimation: 'CURL_SHADOW' });
    f2.api.recalc(0);
    const st75 = f2.api.getState();
    const sheet75 = f2.doc.getElementById('paged-engine-style')?.textContent || '';
    const bodyT75 = f2.doc.body.style.getPropertyValue('transform');
    if (st75.condensePct === 75 && st75.pageW === 400 && st75.total === 3 &&
        /scaleX\(0\.75\)/.test(bodyT75) &&
        /transform:scaleX\(1\.3333\)!important/.test(sheet75) &&
        /max-width:75%!important/.test(sheet75) &&
        /svg svg.*transform:none!important/.test(sheet75)) {
      pass('paged condense applies scaleX(0.75), visual pageW, total=3, media counter-scale, and nested svg reset');
    } else {
      fail('paged condense style/transform contract mismatch', JSON.stringify({ st75, bodyT75, sheetLen: sheet75.length }));
    }
    f2.api.setCondensePct(125);
    const st125 = f2.api.getState();
    const sheet125 = f2.doc.getElementById('paged-engine-style')?.textContent || '';
    if (st125.condensePct === 125 && st125.pageW === 400 && st125.total === 5 &&
        /scaleX\(1\.25\)/.test(f2.doc.body.style.getPropertyValue('transform')) &&
        /transform:scaleX\(0\.8\)!important/.test(sheet125)) {
      pass('paged condense applies scaleX(1.25), visual pageW, total=5, and 0.8 media counter-scale');
    } else {
      fail('paged condense 125% contract mismatch', JSON.stringify({ st125, bodyT: f2.doc.body.style.getPropertyValue('transform') }));
    }
    f2.api.setCondensePct(100);
    const st100 = f2.api.getState();
    const sheet100 = f2.doc.getElementById('paged-engine-style')?.textContent || '';
    if (st100.total === 4 && !/scaleX\(/.test(f2.doc.body.style.getPropertyValue('transform')) && !/transform:scaleX\(/.test(sheet100)) {
      pass('paged condense 100% neutral restores exact unscaled transforms, total=4, and CSS');
    } else {
      fail('paged condense 100% left residual scaleX transforms');
    }
  }

  // The supplied styled novel assigns !important padding to body.titlepage
  // and body.toc, so stylesheet order alone cannot override their specificity.
  // All animated copies and the live body must use exactly the same frame,
  // including non-default Condense and asymmetric side margins.
  {
    const f=fixture({className:'titlepage publisher-theme',inline:[['padding-left','0px','important'],['padding-top','4.5em','important']]});
    f.api.configure({marginLeftPx:12,marginRightPx:28,marginTopPx:18,marginBottomPx:30,condensePct:125,pageAnimation:'CURL_SHADOW'});
    f.api.recalc(0);
    const style=f.doc.body.style;
    const expect={'padding-left':'9.6px','padding-right':'22.4px','padding-top':'0px','padding-bottom':'0px','margin-top':'18px','margin-bottom':'30px','column-width':'288px','column-gap':'32px','column-count':'auto','width':'320px','height':'calc(100vh - 48px)'};
    const matches = el => Object.entries(expect).every(([key,value])=>el.style.getPropertyValue(key)===value && el.style.getPropertyPriority(key)==='important');
    if(matches(f.doc.body))pass('publisher important body padding cannot change live page stride');
    else fail('publisher body geometry was not fenced');
    f.api.flip(1);
    const clones=f.created.filter(el=>el.tagName==='BODY' && el.className?.includes('lexi-clone'));
    if(clones.length>=2 && clones.every(el=>el.className.includes('titlepage publisher-theme') && matches(el)))
      pass('animated copies preserve publisher body classes and identical locked frame');
    else fail('animated publisher body/frame mismatch');
    f.finish();
    f.api.setNeighbor('prev','<html><body class="titlepage publisher-theme"><p>fixture</p></body></html>','https://example.invalid/');
    const probe=f.created.filter(el=>el.tagName==='BODY' && el.className==='lexi-clone titlepage publisher-theme').at(-1);
    if(probe && matches(probe))pass('neighbor probe preserves its own body class and page frame');
    else fail('neighbor probe frame/class mismatch');
    f.api.setEnabled(false);
    if(style.getPropertyValue('padding-left')==='0px' && style.getPropertyPriority('padding-left')==='important' &&
       style.getPropertyValue('padding-top')==='4.5em' && style.getPropertyValue('column-gap')==='')
      pass('leaving paged mode restores publisher inline frame values');
    else fail('paged frame leaked publisher overrides into flow');
  }

  {
    const f = fixture();
    const numeric = f.addLink('100'), prose = f.addLink('Chapter 100'), long=f.addLink('123456789');
    f.api.recalc(0);
    const css = f.doc.getElementById('paged-engine-style').textContent;
    if (numeric.hasAttribute('data-lexi-number-link') && !prose.hasAttribute('data-lexi-number-link') &&
        !long.hasAttribute('data-lexi-number-link') && css.includes('a:not([data-lexi-number-link])') &&
        css.includes('a[data-lexi-number-link]{white-space:nowrap!important;overflow-wrap:normal!important;word-break:normal!important;}'))
      pass('numeric navigation chips keep their publisher box model and complete numeral');
    else fail('numeric navigation chips still subject to wrapping/box override');
    numeric.textContent='A chapter'; f.api.recalc(0);
    if(!numeric.hasAttribute('data-lexi-number-link'))pass('numeric link marker clears when text changes');
    else fail('stale numeric link marker');
    // Publisher table layout owns the intrinsic allocation of image cells.
    // A global fixed-layout override makes a tiny declared picture column
    // paint its full-sized image outside the visible page.
    if (!/table[^{}]*\{[^{}]*table-layout\s*:\s*fixed\s*!important/i.test(css))
      pass('paged CSS preserves author table layout and intrinsic image-cell sizing');
    else fail('paged CSS globally forces a fixed table layout');
    // One shared descendant selector covers actual body + non-live cloned
    // bodies under html and the previously omitted div/heading max-width.
    const widthRule=css.split('}').find(r=>r.includes('max-width:100%!important;box-sizing:border-box!important;') && r.includes('html body div'));
    if(widthRule && widthRule.includes('html body h1') && !widthRule.includes('html>body') && !widthRule.includes('#lexi-turn-stage'))
      pass('styled panels and headings use the same live, stage and probe geometry rules');
    else fail('styled panel maximum width differs between live and stage');
  }
  {
    const f = fixture();
    f.addMarquee(1);
    f.api.recalc(0);
    const queries = f.mediaQueries;
    f.api.configure({pageAnimation:'CURL_SHADOW',speedMs:300});
    f.api.flip(1); f.finish();
    if (!f.doc.getElementById('lexi-turn-stage') && f.api.getState().page===1 &&
        f.committedTurns===1 && f.api.getState().lastTurnRenderer?.effective==='NONE' &&
        f.unavailable.length===1 && f.unavailable[0].style==='CURL_SHADOW' &&
        f.unavailable[0].token==='123')
      pass('unsafe native marquee never silently substitutes Slide for selected Curl');
    else fail('unsafe marquee fallback is still misleading');
    f.api.flip(-1); f.finish();
    if (f.unavailable.length===1 && f.api.getState().page===0 && f.committedTurns===2)
      pass('unavailable animation notice is once per chapter/style; reverse commits once');
    else fail('unavailable animation notice spam or wrong commit');
    f.api.configure({pageAnimation:'SLIDE'});
    f.api.flip(1);
    const intermediate=f.doc.body.style.getPropertyValue('transform');
    if(!f.doc.getElementById('lexi-turn-stage') && intermediate!=='translate3d(-400px, 0, 0)' &&
        f.api.getState().lastTurnRenderer?.effective==='SLIDE') pass('explicit Slide uses live strip without cloning marquee');
    else fail('selected Slide did not use live strip');
    f.finish();
    if (f.mediaQueries === queries && f.api.getState().page===1 && f.committedTurns===3 &&
        f.doc.body.style.getPropertyValue('transform')==='translate3d(-400px, 0, 0)')
      pass('live-strip Slide commits exact page once without a new scan');
    else fail('live-strip Slide commit or scan regression');
    f.pointer('pointerdown',300,400,0);
    f.pointer('pointermove',280,400,200);
    f.pointer('pointercancel',280,400,10);
    if(f.api.getState().page===1&&f.committedTurns===3&&
       f.doc.body.style.getPropertyValue('transform')==='translate3d(-400px, 0, 0)')
      pass('cancelled live-strip drag restores exact page without commit');
    else fail('cancelled live marquee drag lost position');
  }
  {
    for(const selected of ['CURL_SHADOW','SLIDE','COVER','SHIFT','FADE']) {
      const f=fixture();f.addStillImage();f.api.recalc(0);f.api.configure({pageAnimation:selected});
      f.api.flip(1);
      if(f.api.getState().stillImageCandidate&&f.api.getState().lastTurnRenderer?.effective===selected&&
         f.doc.getElementById('lexi-turn-stage')?.classList.contains('lexi-on')&&f.unavailable.length===0)
        pass('decoded image with matching clone geometry honors '+selected);
      else fail('matching illustrated stage failed '+selected);
      f.finish();
      if(f.api.getState().page!==1||f.committedTurns!==1)fail('illustrated turn commit '+selected);
      f.api.flip(-1);f.finish();
      if(f.api.getState().page!==0||f.committedTurns!==2)fail('illustrated reverse commit '+selected);
    }
    for(const options of [{differentClone:true},{loaded:false},{src:'img/animated.gif'}]) {
      const f=fixture();f.addStillImage(options);f.api.recalc(0);f.api.configure({pageAnimation:'CURL_SHADOW'});
      f.api.flip(1);f.finish();
      if(f.api.getState().lastTurnRenderer?.effective==='NONE'&&f.unavailable.length===1&&
         !f.doc.getElementById('lexi-turn-stage')?.classList.contains('lexi-on')&&f.api.getState().page===1&&f.committedTurns===1)
        pass('unverified or unsuitable image holds real page with an explicit fallback');
      else fail('unverified illustration was animated or committed incorrectly');
    }
  }

  {
    const f=fixture();
    f.api.configure({pageAnimation:'CURL_SHADOW'});
    f.api.setChapters({hasPrev:true,hasNext:true});
    f.api.setNeighbor('prev','<html><body><img src="poster.jpg"><p>Second page</p></body></html>','https://example.invalid/');
    f.api.flip(-1);
    if (!f.doc.getElementById('lexi-turn-stage') && f.boundaryTurns.join(',')==='-1' &&
        f.doc.body.style.getPropertyValue('transform')==='translate3d(0px, 0, 0)' && !f.api.flip(-1))
      pass('image-rich previous chapter retains current surface and requests real last page exactly once');
    else fail('image-rich previous chapter still reveals provisional first-page clone');
    f.finish();
    const plain=fixture();plain.api.configure({pageAnimation:'CURL_SHADOW'});
    plain.api.setChapters({hasPrev:true,hasNext:true});
    plain.api.setNeighbor('prev','<html><body><p>Plain previous</p></body></html>','https://example.invalid/');
    plain.api.flip(-1);
    if (plain.doc.getElementById('lexi-turn-stage'))pass('ordinary backward chapter turn retains selected animation');
    else fail('plain previous chapter unnecessarily lost animation');
    plain.finish();
  }

  {
    const f = fixture();
    f.addRule('#publisher-panel', {position:'fixed'});
    f.api.recalc(0);
    f.api.flip(1);
    if (!f.doc.getElementById('lexi-turn-stage') && f.api.getState().compatibility.reasons.includes('publisher-rules'))
      pass('publisher IDs/fixed rules trigger cached real-strip fallback before showing copies');
    else fail('publisher rule risk still creates a clone');
    f.finish();
    if (f.api.getState().page===1 && f.committedTurns===1)
      pass('fallback preserves exact page and one commit');
    else fail('fallback moved to wrong page');
    const plain=fixture();
    plain.addRule('#absent-panel', {position:'fixed'}, false);
    plain.api.recalc(0);plain.api.flip(1);
    if(plain.doc.getElementById('lexi-turn-stage')&&plain.api.getState().compatibility.cloneSafe)
      pass('shared CSS for an absent special panel does not disable ordinary chapter animation');
    else fail('unrelated publisher CSS unnecessarily disabled normal animation');
    plain.finish();

  }
  {
    // Both missing next previews and different publisher heads are ambiguous.
    for (const [direction,neighbor] of [[1,null],[-1,'<html><head><style>p{font-size:29px}</style></head><body><p>Different head</p></body></html>'],
      [1,'<html><body><img src="late.png"><p>Image on next</p></body></html>']]) {
      const f=fixture();
      f.api.setChapters({hasPrev:true,hasNext:true});
      if (direction===1) f.api.goToPage(f.api.getState().total-1,false);
      if (neighbor) f.api.setNeighbor(direction===1?'next':'prev',neighbor,'https://example.invalid/');
      const page=f.api.getState().page, transform=f.doc.body.style.getPropertyValue('transform');
      f.api.flip(direction);
      const blocked = !f.api.flip(direction);
      const stayed = !f.doc.getElementById('lexi-turn-stage') && f.api.getState().page===page &&
        transform===f.doc.body.style.getPropertyValue('transform') && f.boundaryTurns.join(',')===String(direction);
      f.finish(); // no actual native chapter was accepted: watchdog unlocks JS
      const unlocked = f.api.flip(direction);
      if (blocked && stayed && unlocked && f.api.getState().page===page)
        pass('ambiguous boundary holds outgoing page, emits once, and unlocks on declined handoff');
      else fail('ambiguous boundary exposed wrong content or failed timeout recovery');
    }
  }
  {
    const f=fixture();
    f.api.setChapters({hasPrev:true,hasNext:true});
    f.api.flip(-1);
    const stale=f.boundarySequences.at(-1);
    const declined=f.api.acknowledgeBoundary(stale,false);
    const unlocked=f.api.flip(-1);
    const current=f.boundarySequences.at(-1);
    const ignored=!f.api.acknowledgeBoundary(stale,true);
    const acknowledged=f.api.acknowledgeBoundary(current,true);
    f.api.confirmBoundarySurface();
    f.finish();
    const held=!f.api.flip(-1);
    f.api.cancelBoundarySurface();
    const retry=f.api.flip(-1);
    if(declined&&unlocked&&ignored&&acknowledged&&held&&retry&&f.api.getState().page===0)
      pass('native boundary acknowledgement fences stale generation, declines immediately, and preserves paint until candidate success/failure');
    else fail('native acknowledgement or hold rollback contract');
  }
  {
    const f=fixture();
    const block=f.addWideBlock();
    f.api.recalc(0);
    const fixed=f.api.getState().compatibility;
    f.api.setEnabled(false);
    if (fixed.corrections===1 && !fixed.cloneSafe && !fixed.unresolved &&
        block.style.getPropertyValue('min-width')==='620px' && block.style.getPropertyPriority('min-width')==='important')
      pass('measured minimum-width correction is scoped and restores exact publisher declaration in Flow');
    else fail('measured correction or restoration mismatch');
    const bad=fixture();
    const stubborn=bad.addWideBlock(false);
    bad.api.recalc(0);
    if (bad.api.getState().compatibility.unresolved && bad.api.getState().compatibility.corrections===0 &&
        stubborn.style.getPropertyValue('min-width')==='620px' && bad.api.isEnabled())
      pass('unsuccessful measured correction rolls back without disabling native Paged mode');
    else fail('unverified correction retained or Paged preference silently changed');
  }
  {
    const f=fixture();
    f.api.flip(1);
    f.api.flip(1);
    f.finish();
    if(f.api.getState().page===2 && f.committedTurns===2)pass('rapid adjacent flips recalculate from newly committed page');
    else fail('rapid flips reuse obsolete target');
  }
  {
    const f=fixture();
    f.api.setChapters({hasPrev:true,hasNext:true});
    f.api.goToPage(f.api.getState().total-1,false);
    f.api.setNeighbor('next','<html><body><p>Plain next</p></body></html>','https://example.invalid/');
    f.api.flip(1);
    const stage=f.doc.getElementById('lexi-turn-stage');
    f.api.setNeighbor('next','<html><body><img src="new.png"></body></html>','https://example.invalid/');
    if(stage && f.doc.getElementById('lexi-turn-stage')===stage)
      pass('new neighbor payload does not detach currently visible turn surfaces');
    else fail('active neighbor turn surface removed before settle');
    f.finish();
  }

  {
    const f=fixture();
    const columns=[1];
    f.addSentence(18,columns);
    f.api.goToPage(1,false);
    f.api.captureStyleAnchor();
    const prior=f.positions.length;
    f.api.reassertStyles(false);
    if (f.positions.length===prior) pass('style reassertion can defer measurement until the single final recalc');
    else fail('style reassertion remeasured prematurely');
    f.api.refreshPaint();
    if (f.positions.length===prior && f.api.getState().page===1)
      pass('paint-only refresh neither remeasures nor changes position');
    else fail('paint-only refresh disturbed pagination');
    columns[0]=2;
    f.api.recalc();
    if (f.api.getState().page===2 && f.positions.at(-1).visible===18)
      pass('typography reflow preserves visible sentence instead of old page index');
    else fail('typography reflow lost visible sentence');
    f.api.captureStyleAnchor();
    columns[0]=3;
    f.api.goToPage(0,false);
    f.api.recalc();
    if (f.api.getState().page===0) pass('explicit page navigation clears style anchor');
    else fail('style anchor overrode explicit page navigation');
  }
  {
    const f=fixture(); f.api.configure({pageAnimation:'NONE'});
    f.api.recalc(1); f.api.goToRatio(.5,false);
    if(f.committedTurns===0)pass('restores do not trigger turn haptics');
    else fail('restore triggered committed turn event');
    f.api.flip(1);
    if(f.committedTurns===1)pass('instant user turn emits one commit event');
    else fail('instant page turn commit count');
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
  const presentationProbe = surface.match(/internal fun buildReaderPresentationProbe\([^)]*\): String =\s*"""([\s\S]*?)"""\.trimIndent/)?.[1];
  if (!presentationProbe) fail('presentation readiness probe exists');
  else {
    const root={clientWidth:390,clientHeight:700,scrollWidth:390,scrollHeight:700,getBoundingClientRect(){return {};}};
    const body={scrollWidth:1170,scrollHeight:700};
    const page={page:2,total:3,layoutRevision:4};
    const doc={documentElement:root,body,readyState:'complete',fonts:{status:'loaded'},images:[]};
    const w={scrollX:0,scrollY:0,LexiPaged:{getState:()=>page}};
    const run=(visible=true)=>vm.runInNewContext(presentationProbe.replaceAll('$includeVisibleImages',String(visible)),{document:doc,window:w});
    const initial=run();
    doc.fonts.status='loading';
    const fontsWait=run()==='waiting';
    doc.fonts.status='loaded';
    doc.images=[{complete:false,loading:'eager'}];
    const imagesWait=run()==='waiting';
    doc.images=[{complete:false,loading:'eager',naturalWidth:800,naturalHeight:600,getBoundingClientRect:()=>({left:800,right:900,top:0,bottom:100})}];
    const knownOffscreen=run()===initial && run(false)===initial;
    doc.images=[{complete:false,loading:'lazy',getBoundingClientRect:()=>({left:800,right:900,top:0,bottom:100})}];
    const offscreen=run()===initial;
    doc.images=[{complete:false,loading:'lazy',getBoundingClientRect:()=>({left:10,right:110,top:0,bottom:100})}];
    const visibleWait=run()==='waiting' && doc.images[0].loading==='eager';
    doc.images=[{complete:true}];page.layoutRevision++;
    const reflow=run();
    if(initial.startsWith('ready:')&&fontsWait&&imagesWait&&knownOffscreen&&offscreen&&visibleWait&&reflow.startsWith('ready:')&&reflow!==initial)
      pass('geometry probe awaits relevant resources, not offscreen lazy images, and detects late layout changes');
    else fail('presentation readiness probe accepts provisional layout or blocks unrelated images');
    if(surface.includes('painted == positioned')&&surface.includes('isReaderPresentationReady(painted)')&&!surface.includes('650L')&&!surface.includes('1_000L'))
      pass('native handoff requires matching geometry after visual-state callback without timer-forced reveal');
    else fail('native handoff still has timer-forced reveal or no post-paint validation');
  }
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
  const pagedBoundarySource=read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  const readerBoundarySource=read('app/src/main/java/com/example/ui/screens/ReaderScreen.kt');
  if(pagedBoundarySource.includes('fun onChapterBoundaryRequested(direction: Int, sequence: Int)')&&
     pagedBoundarySource.includes('acknowledgeBoundary($sequence,$accepted)')&&
     pagedBoundarySource.includes('onPrevChapterRequested: () -> Boolean')&&
     pagedBoundarySource.includes('onNextChapterRequested: () -> Boolean')&&
     readerBoundarySource.includes('if (!isTargetMode || uiState.currentChapterIndex <= 0) return@request false')&&
     surface.includes('confirmBoundarySurface()')&&surface.includes('cancelBoundarySurface()'))
    pass('native chapter acceptance/decline and surface ownership both acknowledge the exact JS request');
  else fail('native chapter acknowledgement path incomplete');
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
      reader.includes('onUserPageNavigation = { if (isTargetMode) followEnabled = false }') &&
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
      freeze.includes('Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {') && freeze.includes('freezeViewport()') &&
      freeze.includes('Lifecycle.Event.ON_RESUME -> {') && freeze.includes('if (!utilityState.resumeBlocked) viewportFrozen = false') &&
      (reader.match(/freezeViewport\(\)\s+onBack\(\)/g) || []).length === 2)
    pass('back and lifecycle exits save once before freezing, resume unlocks');
  else fail('back and lifecycle exits save once before freezing, resume unlocks');
  const utility=fs.readFileSync(path.join(root,'app/src/main/java/com/example/ui/components/ReaderUtilityActions.kt'),'utf8');
  if (utility.includes('freeze()\n                state.backupBusy=true') &&
      freeze.includes('awaitViewportSaves={viewModel.awaitViewportSaves()}') &&
      utility.includes('awaitSaves()') &&
      utility.includes('repository.importFromUri(uri,restoreReaderOptions=includeDisplay,strictBookIdentity=true)') &&
      utility.includes('freeze();exit()'))
    pass('restore freezes and awaits previous viewport writes before merging');
  else fail('restore freezes and awaits previous viewport writes before merging');
  if (/onProgressRatioChanged = \{ ratio ->\s+if \(isTargetMode && !viewportFrozen\)/.test(reader) &&
      /onScrollChanged = \{ y ->\s+if \(isTargetMode && !viewportFrozen\)/.test(reader) &&
      reader.includes('if (isTargetMode && !viewportFrozen) chapterProgressRatio = fraction') &&
      (reader.match(/onPageStateChanged = \{ cur, tot ->\s+if \(isTargetMode && !viewportFrozen\)/g) || []).length === 2)
    pass('late exit-time page and scroll reports cannot update the saved viewport');
  else fail('late exit-time page and scroll reports cannot update the saved viewport');
  const paged = read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  const flow = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  if (reader.includes('for (renderMode in renderModes) key(renderMode)') &&
      reader.includes('presentedReaderMode?.takeIf { it != readerSettings.readingMode }') &&
      reader.includes('modeHandoffPending && modeHandoffSentence == null') &&
      reader.includes('listOfNotNull(presentedReaderMode)') &&
      reader.indexOf('Quiet 24.dp Running Footer') < reader.indexOf('Floating top chrome') &&
      reader.indexOf('Floating top chrome') < reader.indexOf('Floating bottom chrome') &&
      reader.indexOf('Floating bottom chrome') < reader.indexOf('Native paint-only overlays') &&
      paged.includes('latestOnDocumentPresented()') &&
      flow.includes('latestOnDocumentPresented()') &&
      paged.includes('window.LexiPaged.getVisibleSentenceIndex()') &&
      flow.includes('buildVisibleFlowSentenceProbe()') &&
      paged.includes('$handoffPositionJs') &&
      flow.includes('+ "\\n" + handoffScript, canPresent'))
    pass('mode handoff captures outgoing visible sentence before incoming paint; floating chrome does not resize document');
  else fail('mode handoff or fixed viewport chrome regression');


}

function checkModeHandoffAnchor() {
  const flow = read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  const paged = read('app/src/main/java/com/example/ui/components/PagedReader.kt');
  const probe = flow.match(/internal fun buildVisibleFlowSentenceProbe[^]*?= """([^]*?)"""\.trimIndent/)?.[1];
  const flowPosition = flow.match(/internal fun buildFlowHandoffPositionScript[^]*?return """([^]*?)"""\.trimIndent/)?.[1];
  const pagedPosition = paged.match(/internal fun buildPagedHandoffPositionScript[^]*?return """([^]*?)"""\.trimIndent/)?.[1];
  const speechPosition = flow.match(/internal fun buildFlowSpeechHandoffPositionScript[^]*?return """([^]*?)"""\.trimIndent/)?.[1];
  if (!probe || !flowPosition || !pagedPosition || !speechPosition) { fail('mode handoff scripts are present'); return; }
  const before = {left: 0, right: 150, top:-60,bottom:-40};
  const current = {left:10,right:200,top:-4,bottom:14};
  const after = {left:10,right:200,top:720,bottom:740};
  const nodes = [before,current,after].map((r,i)=>({getClientRects:()=>[r],getAttribute:()=>['6','7','8'][i]}));
  const visible = vm.runInNewContext(probe,{window:{innerHeight:600,innerWidth:390},document:{querySelectorAll:()=>nodes}});
  if (visible === 7) pass('mode handoff captures actual first visible sentence from outgoing Flow'); else fail('outgoing Flow anchor was not visible', String(visible));
  const blank = vm.runInNewContext(probe,{window:{innerHeight:600,innerWidth:390},document:{querySelectorAll:()=>[]}});
  if (blank === -1) pass('ornamental chapter fallback does not invent a sentence'); else fail('unexpected handoff anchor for no-text page');
  const fill = (script, sentence)=>script.replace(/\$sentence/g,String(sentence)).replace(/\$fallback/g,'0.42');
  let calls=[];
  vm.runInNewContext(fill(flowPosition,7),{window:{innerHeight:500,scrollTo:({top})=>calls.push(['ratio',top])},document:{documentElement:{scrollHeight:1000},querySelector:()=>({scrollIntoView:opts=>calls.push(['sentence',opts.block,opts.behavior])})}});
  if (JSON.stringify(calls) === JSON.stringify([['sentence','start','instant']])) pass('Flow handoff uses a non-animated sentence restore before reveal'); else fail('Flow incorrectly used fallback ratio',JSON.stringify(calls));
  calls=[];
  const lexipaged = {goToRatio:(r,a)=>calls.push(['ratio',r,a]),pageForElement:()=>3,goToPage:(p,a)=>calls.push(['page',p,a])};
  vm.runInNewContext(fill(pagedPosition,7),{window:{LexiPaged:lexipaged,innerHeight:600,innerWidth:390},document:{querySelector:()=>({getClientRects:()=>[{left:800,right:900,top:30,bottom:50}]})}});
  if (JSON.stringify(calls) === JSON.stringify([['ratio',.42,false],['page',3,false]])) pass('Paged handoff corrects mismatched ratio to actual sentence, without animation'); else fail('Paged handoff failed exact sentence restore',JSON.stringify(calls));
  calls=[];
  vm.runInNewContext(fill(pagedPosition,7),{window:{LexiPaged:lexipaged,innerHeight:600,innerWidth:390},document:{querySelector:()=>({getClientRects:()=>[current]})}});
  if (JSON.stringify(calls) === JSON.stringify([['ratio',.42,false]])) pass('Paged handoff does not force backward page when saved ratio already shows sentence'); else fail('Paged handoff changed visible correct page',JSON.stringify(calls));
  calls=[];
  vm.runInNewContext(speechPosition.replace(/\$sentence/g,'7').replace(/\$anchor/g,'.4'),{window:{innerHeight:600,pageYOffset:200,scrollTo:({top,behavior})=>calls.push([top,behavior])},document:{querySelector:()=>({getBoundingClientRect:()=>({top:180,height:20})})}});
  if (JSON.stringify(calls) === JSON.stringify([[150,'instant']])) pass('Flow speech handoff matches live follow offset before first paint'); else fail('speech handoff position differs from live follow',JSON.stringify(calls));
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
  if (screen.includes('if (benchmarkRun == null && !viewportFrozen && viewportPresented && !uiState.isLoading && uiState.book?.id == bookId)') &&
      !screen.includes('LaunchedEffect(uiState.currentChapterIndex) {\n        if (readerSettings.readingMode == ReaderMode.PAGED)'))
    pass('no placeholder page saved before actual presentation');
  else fail('no placeholder page saved before actual presentation');
}

function checkScrollTypographyAnchor() {
  const source=read('app/src/main/java/com/example/ui/components/EpubWebView.kt');
  const match=source.match(/internal fun buildScrollTypographyUpdateScript\(update: String\): String = """([\s\S]*?)"""\.trimIndent\(\)/);
  if(!match) { fail('scroll typography anchor script exists'); return; }
  const code=match[1].replace('$update','position += 160;');
  for (const selected of [false,true]) {
    let scroll=0,position=30;
    const rect=()=>({top:position,bottom:position+20,left:20,right:100});
    const anchor={getClientRects:()=>[rect()],getBoundingClientRect:rect};
    const sandbox={
      get position(){return position;},set position(v){position=v;},
      window:{innerHeight:800,getSelection:()=>({isCollapsed:!selected}),scrollBy:(x,y)=>{scroll+=y}},
      document:{body:{querySelectorAll:()=>[anchor],contains:()=>true}}
    };
    vm.runInNewContext(code,sandbox);
    if(scroll===(selected?0:160))pass(selected?'selection survives style update without forced scroll':'scroll style update retains sentence offset');
    else fail('scroll typography anchor',String(scroll));
  }
}

function checkReadingAids() {
  const script=read('app/src/main/assets/reader-aids.js');
  checkParses('reader-aids.js',script);
  // Tiny deterministic DOM fixture implementing the real operations used by the
  // presentation script. No browser/network dependency for CI.
  const doc={documentElement:{lang:'en'}};
  class N {
    constructor(tag,text,attrs={}){
      this.tag=tag;this.nodeType=tag==='#text'?3:tag==='#fragment'?11:1;
      this.nodeValue=text||'';this.attrs={...attrs};this.children=[];this.parentNode=null;this.ownerDocument=doc;
    }
    get parentElement(){return this.parentNode?.nodeType===1?this.parentNode:null;}
    get firstChild(){return this.children[0]||null;}
    get textContent(){return this.nodeType===3?this.nodeValue:this.children.map(n=>n.textContent).join('');}
    set textContent(v){this.children=[];if(this.nodeType===3)this.nodeValue=v;else this.appendChild(new N('#text',v));}
    setAttribute(k,v){this.attrs[k]=v;}
    appendChild(n){if(n.nodeType===11){while(n.firstChild)this.appendChild(n.firstChild);return n;}
      if(n.parentNode)n.parentNode.removeChild(n);n.parentNode=this;this.children.push(n);return n;}
    removeChild(n){this.children.splice(this.children.indexOf(n),1);n.parentNode=null;return n;}
    insertBefore(n,ref){if(n.parentNode)n.parentNode.removeChild(n);const i=this.children.indexOf(ref);this.children.splice(i,0,n);n.parentNode=this;return n;}
    replaceChild(n,old){if(n.nodeType===11){while(n.firstChild)this.insertBefore(n.firstChild,old);}else this.insertBefore(n,old);this.removeChild(old);}
    closest(query){let n=this;while(n){if(query.split(',').includes(n.tag))return n;n=n.parentElement;}return null;}
    querySelectorAll(sel){
      const out=[];function walk(n){for(const c of n.children){
        if(sel==='.lexi-s[data-idx]' ? c.attrs.class==='lexi-s' && 'data-idx' in c.attrs :
          ['bold','first'].includes(c.attrs['data-lexi-reader-aid']))out.push(c);
        walk(c);
      }}walk(this);return out;
    }
    normalize(){for(let i=0;i<this.children.length-1;){const a=this.children[i],b=this.children[i+1];
      if(a.nodeType===3&&b.nodeType===3){a.nodeValue+=b.nodeValue;this.removeChild(b);}else i++;}}
  }
  doc.createElement=t=>new N(t);
  doc.createTextNode=t=>new N('#text',t);
  doc.createDocumentFragment=()=>new N('#fragment');
  doc.createTreeWalker=root=>{const nodes=[];function walk(n){if(n.nodeType===3)nodes.push(n);else n.children.forEach(walk);}walk(root);return{nextNode:()=>nodes.shift()||null};};
  const body=doc.body=new N('body'), p=body.appendChild(new N('p'));
  const s1=p.appendChild(new N('span','',{class:'lexi-s','data-idx':'7'}));
  s1.appendChild(new N('#text','Hello, '));
  const em=s1.appendChild(new N('em'));em.textContent='world';
  s1.appendChild(new N('#text','! '));
  const ruby=s1.appendChild(new N('ruby'));ruby.textContent='漢字';
  const s2=p.appendChild(new N('span','',{class:'lexi-s','data-idx':'8'}));s2.textContent=' Next phrase.';
  const initial=body.textContent;
  const sandbox={document:doc,NodeFilter:{SHOW_TEXT:4},Intl,console};sandbox.window=sandbox;
  vm.runInNewContext(script,sandbox);
  sandbox.lexiApplyReadingAids(true,true);
  let wrappers=body.querySelectorAll('[data-lexi-reader-aid="bold"],[data-lexi-reader-aid="first"]');
  if(body.textContent===initial && s1.attrs['data-idx']==='7' && s2.attrs['data-idx']==='8' &&
     ruby.children.length===1 && ruby.firstChild.nodeType===3 && wrappers.some(w=>w.attrs['data-lexi-reader-aid']==='bold' && w.textContent==='Hel'))
    pass('bionic emphasis preserves sentence IDs, exact text, ruby, and inline emphasis');
  else fail('bionic aid changed original text or IDs');
  if(wrappers.filter(w=>w.attrs['data-lexi-reader-aid']==='first').map(w=>w.textContent).join('')==='Hello')
    pass('first-word tint occurs once per prose paragraph');
  else fail('first-word tint repeated at sentence boundary');
  const count=wrappers.length;
  if(!sandbox.lexiApplyReadingAids(true,true) && body.querySelectorAll('[data-lexi-reader-aid="bold"],[data-lexi-reader-aid="first"]').length===count)
    pass('identical aid settings do not rewrite DOM');
  else fail('aid pass not idempotent');
  sandbox.lexiApplyReadingAids(false,false);
  if(body.textContent===initial && em.textContent==='world' && s1.children.includes(em) &&
    body.querySelectorAll('[data-lexi-reader-aid="bold"],[data-lexi-reader-aid="first"]').length===0)
    pass('turning reading aids off restores publisher nodes and exact words');
  else fail('reading aids did not restore publisher nodes');
}

function checkAnnotationStyles(injected) {
  const win=loadReader(injected);
  const doc=win.document;
  const published=[];
  const added=[];
  const span={classList:{add(){},remove(){}},style:{setProperty(){},removeProperty(){}},
    setAttribute(k,v){this[k]=v;},removeAttribute(k){delete this[k];}};
  doc.querySelectorAll=selector=>selector.startsWith('.lexi-s[data-idx=')?[span]:[];
  doc.head.appendChild=el=>published.push(el.textContent);
  win.CSS={highlights:new Map()};
  win.Highlight=class {add(range){added.push(range);}};
  win.lexiRangeWithin=()=>({getBoundingClientRect(){return {top:0,bottom:1};}});
  win.lexiApplyUserHighlights([
    {id:1,sentenceIndex:0,startOffset:0,endOffset:3,colorHex:'#ABCDEF'},
    {id:2,sentenceIndex:0,startOffset:3,endOffset:5,colorHex:'#ABCDEF',style:'UNDERLINE'},
    {id:3,sentenceIndex:0,startOffset:5,endOffset:6,colorHex:'#ABCDEF',style:'WAVY'},
    {id:4,sentenceIndex:0,startOffset:6,endOffset:7,colorHex:'#ABCDEF',style:'STRIKE'},
    {id:5,sentenceIndex:0,startOffset:7,endOffset:8,colorHex:'bad;evil{}',style:'bad'}
  ]);
  if(added.length===5 && win.CSS.highlights.size===5 && published.some(s=>s.includes('background-color: #ABCDEF')) &&
    published.some(s=>s.includes('underline solid #ABCDEF')) && published.some(s=>s.includes('underline wavy #ABCDEF')) &&
    published.some(s=>s.includes('line-through solid #ABCDEF')) && published.every(s=>!s.includes('evil')))
    pass('annotation style groups preserve legacy fill and new per-note safe decorations');
  else fail('annotation styles grouping or safe fallback',JSON.stringify(published));
  delete win.CSS;
  win.lexiApplyUserHighlights([{id:6,sentenceIndex:0,startOffset:0,endOffset:3,colorHex:'#ABCDEF',style:'UNDERLINE'}]);
  if(span['data-lexi-annotation']==='UNDERLINE')pass('older WebView uses whole-sentence decoration fallback');
  else fail('old WebView annotation fallback');
}

function checkTapZones(win) {
  const samples=[[2,2,0],[150,2,1],[380,2,2],[2,300,3],[200,400,4],[380,400,5],[0,790,6],[200,790,7],[400,800,8]];
  if(samples.every(([x,y,z])=>win.lexiReaderTapZone(x,y,400,800)===z) && win.lexiReaderTapZone(NaN,0,0,0)===4)
    pass('nine tap zones correctly clamp edges and recover menu on invalid coordinates');
  else fail('tap zone math');
}
function checkPublisherFonts() {
  const asset=fs.readFileSync(path.join(root,'app/src/main/assets/reader-publisher-fonts.js'),'utf8');
  checkParses('publisher-font mapping JS',asset);
  function style(value,priority='') {
    let v=value,p=priority, writes=0;
    return {getPropertyValue:()=>v,getPropertyPriority:()=>p,setProperty:(name,newValue,newPriority)=>{v=newValue;p=newPriority;writes++;},
      get value(){return v;},get priority(){return p;},get writes(){return writes;}};
  }
  const a=style('"Book Serif", serif','important'), b=style('Other, serif'), nested=style('"Book Serif"'), inline=style('"Book Serif",serif'), ignored=style('"Book Serif"'), descriptor=style('"Book Serif"');
  const publisher={ownerNode:{id:'publisher'},cssRules:[{selectorText:'p',style:a},{selectorText:'h1',style:b},
    {cssRules:[{selectorText:'.nested',style:nested}]},{style:descriptor}]};
  const internal={ownerNode:{id:'lexi-theme-style'},cssRules:[{selectorText:'p',style:ignored}]};
  const rootNode={querySelectorAll:()=>[{style:inline,closest:()=>null}]};
  const win={document:{styleSheets:[publisher,internal],body:rootNode}};
  win.window=win; vm.runInContext(asset,vm.createContext(win));
  const map=[{family:'book serif',stack:'LexiSans, sans-serif'}];
  win.lexiApplyPublisherFonts(map);
  const first=a.value==='LexiSans, sans-serif'&&a.priority==='important'&&nested.value===a.value&&inline.value===a.value&&
    b.value==='Other, serif'&&ignored.value==='"Book Serif"'&&descriptor.value==='"Book Serif"';
  const writes=a.writes;
  const second=win.lexiApplyPublisherFonts(map)===false&&a.writes===writes;
  const clone=style('"Book Serif"');
  win.lexiApplyPublisherFontsTo({style:clone,querySelectorAll:()=>[]});
  win.lexiApplyPublisherFonts([]);
  const restored=a.value==='"Book Serif", serif'&&a.priority==='important'&&inline.value==='"Book Serif",serif'&&nested.value==='"Book Serif"';
  if(first&&second&&restored&&clone.value==='LexiSans, sans-serif')pass('publisher font mapping matches exact families, preserves priority and restores without extra writes');
  else fail('publisher font mapping exact cascade, idempotence or restoration');
}

function checkTypographyAids() {
  const script = read('app/src/main/assets/reader-typography-aids.js');
  checkParses('reader-typography-aids.js', script);

  const engineSrc = read('app/src/main/assets/paged-engine.js');
  if (engineSrc.includes('global.__lexiPagedMarginLeftPx = g.left;') &&
      engineSrc.includes('global.lexiApplyTypographyAids(document.body, global.__lexiTypographyConfig)') &&
      engineSrc.includes('global.lexiApplyTypographyAidsTo(probe, global.__lexiTypographyConfig)') &&
      engineSrc.includes('global.lexiApplyTypographyAidsTo(nextEl, global.__lexiTypographyConfig)')) {
    pass('paged-engine.js wires R1/R2/R3 typography aids to body, probes, and neighbor clones');
  } else {
    fail('paged-engine.js wires R1/R2/R3 typography aids to body, probes, and neighbor clones');
  }

  function makeTypoFixture(opts = {}) {
    const styleSheets = opts.styleSheets || [];
    const themeEl = { id: 'lexi-theme-style', disabled: false };
    const userEl = { id: 'lexi-user-css', disabled: false };
    const doc = { styleSheets };

    class Elem {
      constructor(tag, attrs = {}, parent = null) {
        this.tagName = tag.toUpperCase();
        this.nodeType = tag === '#text' ? 3 : 1;
        this.nodeValue = '';
        this.attrs = { ...attrs };
        this.children = [];
        this.parentNode = parent;
        this.ownerDocument = doc;
        this._inlineStyle = { ...((attrs && attrs._style) || {}) };
        this._comp = { ...((attrs && attrs._comp) || {}) };
        this._pseudo = (attrs && attrs._pseudo) || null;
        this._quoteVisualW = attrs && attrs._quoteVisualW;
        const props = {};
        const self = this;
        this.style = {
          get textAlign() { return self._inlineStyle.textAlign || ''; },
          setProperty(k, v) { props[k] = String(v); },
          getPropertyValue(k) { return props[k] || ''; },
          removeProperty(k) { delete props[k]; }
        };
        this.classList = {
          contains(cls) {
            return String(self.attrs.class || '').split(/\s+/).includes(cls);
          }
        };
      }
      get id() { return this.attrs.id || ''; }
      set id(v) { this.attrs.id = v; }
      get parentElement() { return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null; }
      get childNodes() { return this.children; }
      get firstChild() { return this.children[0] || null; }
      get nextSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx >= 0 && idx + 1 < this.parentNode.children.length ? this.parentNode.children[idx + 1] : null;
      }
      get textContent() {
        if (this.nodeType === 3) return this.nodeValue;
        return this.children.map(c => c.textContent).join('');
      }
      appendChild(child) {
        if (child.parentNode) {
          const idx = child.parentNode.children.indexOf(child);
          if (idx >= 0) child.parentNode.children.splice(idx, 1);
        }
        child.parentNode = this;
        this.children.push(child);
        return child;
      }
      removeChild(child) {
        const idx = this.children.indexOf(child);
        if (idx >= 0) this.children.splice(idx, 1);
        child.parentNode = null;
        return child;
      }
      addText(t) {
        const tn = new Elem('#text');
        tn.nodeValue = t;
        return this.appendChild(tn);
      }
      setAttribute(k, v) { this.attrs[k] = String(v); }
      getAttribute(k) { return k in this.attrs ? this.attrs[k] : null; }
      removeAttribute(k) { delete this.attrs[k]; }
      matches(sel) {
        const s = sel.trim();
        if (s.startsWith('.')) return this.classList.contains(s.slice(1));
        if (s.startsWith('p.')) return this.tagName === 'P' && this.classList.contains(s.slice(2));
        return this.tagName.toLowerCase() === s.toLowerCase();
      }
      closest(sel) {
        const tags = sel.split(',').map(x => x.trim().toLowerCase());
        let cur = this;
        while (cur && cur.nodeType === 1) {
          for (const item of tags) {
            if (item === '[aria-hidden="true"]' && cur.attrs['aria-hidden'] === 'true') return cur;
            if (cur.tagName.toLowerCase() === item) return cur;
          }
          cur = cur.parentElement;
        }
        return null;
      }
      querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
      querySelectorAll(sel) {
        const out = [];
        const parts = sel.split(',').map(x => x.trim());
        const matchOne = (el, q) => {
          if (q === '[style]') return true;
          if (q.startsWith('[') && q.endsWith(']')) {
            const attr = q.slice(1, -1);
            return attr in el.attrs;
          }
          return el.tagName.toLowerCase() === q.toLowerCase();
        };
        const walk = (n) => {
          for (const c of n.children) {
            if (c.nodeType === 1) {
              if (parts.some(q => matchOne(c, q))) out.push(c);
              walk(c);
            }
          }
        };
        walk(this);
        return out;
      }
      compareDocumentPosition(other) {
        // Simple linear traversal order check
        const order = [];
        const collect = (n) => { order.push(n); for (const c of n.children) collect(c); };
        collect(doc.body);
        const a = order.indexOf(this), b = order.indexOf(other);
        return a >= 0 && b > a ? 4 : 0;
      }
    }

    doc.documentElement = new Elem('html');
    doc.body = new Elem('body', { _comp: opts.bodyComp || { fontFamily: 'Serif', paddingLeft: '0px', paddingRight: '0px', marginLeft: '0px', marginRight: '0px' } }, doc.documentElement);
    doc.documentElement.appendChild(doc.body);
    doc.getElementById = id => (id === 'lexi-theme-style' ? themeEl : id === 'lexi-user-css' ? userEl : null);
    doc.createElement = tag => new Elem(tag);
    doc.createTreeWalker = (el) => {
      const nodes = [];
      const walk = n => { for (const c of n.children) { if (c.nodeType === 3) nodes.push(c); else walk(c); } };
      walk(el);
      return { nextNode: () => nodes.shift() || null };
    };
    doc.createRange = () => {
      let targetNode = null;
      return {
        setStart(n) { targetNode = n; },
        setEnd() {},
        getBoundingClientRect() {
          let cur = targetNode;
          while (cur) {
            if (typeof cur._quoteVisualW === 'number') return { width: cur._quoteVisualW, left: 0 };
            cur = cur.parentNode;
          }
          return { width: 8, left: 0 };
        }
      };
    };

    const sandbox = {
      document: doc,
      NodeFilter: { SHOW_TEXT: 4 },
      Map, Set, WeakMap,
      matchMedia: (q) => ({ matches: q === '(min-width: 100px)' }),
      CSS: { supports: () => false },
      getComputedStyle: (el, pseudo) => {
        if (pseudo === '::first-letter' && el._pseudo) return el._pseudo;
        const c = el._comp || {};
        // Simulate theme override effect only when #lexi-theme-style is NOT disabled
        const indentVal = (!themeEl.disabled && el.attrs && el.attrs['data-lexi-prose-indent'] === '1' && typeof opts.activeIndentPx === 'number')
          ? `${opts.activeIndentPx}px`
          : (c.textIndent || '0px');
        return {
          textAlign: (!themeEl.disabled && opts.forceCenterOverride) ? 'center' : (c.textAlign || 'start'),
          direction: c.direction || 'ltr',
          fontSize: c.fontSize || '16px',
          fontFamily: c.fontFamily || 'Serif',
          textIndent: indentVal,
          paddingLeft: c.paddingLeft || '0px',
          paddingRight: c.paddingRight || '0px',
          marginLeft: c.marginLeft || '0px',
          marginRight: c.marginRight || '0px',
          cssFloat: c.cssFloat || 'none',
          float: c.float || 'none'
        };
      },
      console
    };
    doc.defaultView = sandbox;
    sandbox.window = sandbox;
    sandbox.__lexiForceNativeHangingPunctuation = opts.nativeHanging === true;
    sandbox.__lexiPagedMode = !!opts.pagedMode;
    sandbox.__lexiPagedMarginLeftPx = opts.pagedMarginLeftPx || 0;
    sandbox.__lexiPagedMarginRightPx = opts.pagedMarginRightPx || 0;
    vm.runInContext(script, vm.createContext(sandbox));
    return { doc, win: sandbox, Elem, themeEl };
  }

  // Test 1: R1 + R2 (publisher ::first-letter via @media, inline span.dropcap in .lexi-s, non-cap em)
  {
    const mediaRule = {
      media: { mediaText: '(min-width: 100px)' },
      conditionText: '(min-width: 100px)',
      cssRules: [{ selectorText: 'p.pubcap::first-letter', style: { getPropertyValue: k => (k === 'float' ? 'left' : k === 'font-size' ? '3em' : '') } }]
    };
    const f = makeTypoFixture({ styleSheets: [{ ownerNode: { id: 'pub-css' }, cssRules: [mediaRule] }], activeIndentPx: 24 });
    const b = f.doc.body;

    const h1 = b.appendChild(new f.Elem('h1')); h1.addText('Chapter One');
    const ornament = b.appendChild(new f.Elem('p')); ornament.addText('* * *');
    const pCentered = b.appendChild(new f.Elem('p', { _comp: { textAlign: 'center' } })); pCentered.addText('Signed, Author');
    const pRightLtr = b.appendChild(new f.Elem('p', { _comp: { textAlign: 'right', direction: 'ltr' } })); pRightLtr.addText('Fin.');
    const pRtl = b.appendChild(new f.Elem('p', { dir: 'rtl', _comp: { textAlign: 'right', direction: 'rtl' } })); pRtl.addText('مرحبا بالعالم');

    // Publisher ::first-letter drop cap
    const pPubCap = b.appendChild(new f.Elem('p', { class: 'pubcap' }));
    pPubCap.addText('Long ago there lived a king.');

    // Publisher inline span.dropcap wrapped inside .lexi-s sentence span
    const pSpanCap = b.appendChild(new f.Elem('p'));
    const sentCap = pSpanCap.appendChild(new f.Elem('span', { class: 'lexi-s', 'data-idx': '0' }));
    const dropSpan = sentCap.appendChild(new f.Elem('span', { class: 'dropcap', _comp: { cssFloat: 'left', fontSize: '36px' } }));
    dropSpan.addText('I');
    sentCap.addText('n the beginning.');

    // Normal prose starting with ordinary italic emphasis + containing footnote link
    const pProse = b.appendChild(new f.Elem('p'));
    const sentProse = pProse.appendChild(new f.Elem('span', { class: 'lexi-s', 'data-idx': '1' }));
    const emLead = sentProse.appendChild(new f.Elem('em')); emLead.addText('Quietly');
    sentProse.addText(' she stepped inside');
    const fnRef = sentProse.appendChild(new f.Elem('a', { 'epub:type': 'noteref', href: '#fn1' })); fnRef.addText('1');

    const asideNote = b.appendChild(new f.Elem('aside', { 'epub:type': 'footnote' }));
    const pNote = asideNote.appendChild(new f.Elem('p')); pNote.addText('A footnote explanation.');
    const ul = b.appendChild(new f.Elem('ul'));
    const li = ul.appendChild(new f.Elem('li')); li.addText('Bullet item');

    const origText = b.textContent;

    // 1a. ORIGINAL dropCap + indent 1.5em: publisher drop caps get zero indent; only prose gets indent
    f.win.lexiApplyTypographyAids(b, { usePublisherStyling: true, dropCapMode: 'ORIGINAL', indentEm: 1.5, hangingPunctuation: false, condensePct: 100 });
    const r1Pass =
      !h1.attrs['data-lexi-prose-indent'] &&
      !ornament.attrs['data-lexi-prose-indent'] &&
      !pCentered.attrs['data-lexi-prose-indent'] &&
      !pRightLtr.attrs['data-lexi-prose-indent'] &&
      !pNote.attrs['data-lexi-prose-indent'] &&
      !li.attrs['data-lexi-prose-indent'] &&
      !pPubCap.attrs['data-lexi-prose-indent'] &&
      !pSpanCap.attrs['data-lexi-prose-indent'] &&
      pRtl.attrs['data-lexi-prose-indent'] === '1' &&
      pProse.attrs['data-lexi-prose-indent'] === '1' &&
      b.textContent === origText;
    if (r1Pass) pass('R1: prose indent applies only to genuine prose (RTL start included, footnotes/ornaments/dropcaps excluded)');
    else fail('R1: prose indent eligibility failed', JSON.stringify({
      pubCap: pPubCap.attrs, spanCap: pSpanCap.attrs, rtl: pRtl.attrs, prose: pProse.attrs
    }));

    // 1b. CLAMP mode marks paragraph + pseudo/inline cap without deleting text
    f.win.lexiApplyTypographyAids(b, { usePublisherStyling: true, dropCapMode: 'CLAMP', indentEm: 1.5, hangingPunctuation: false, condensePct: 100 });
    if (pPubCap.attrs['data-lexi-drop-paragraph'] === '1' && pPubCap.attrs['data-lexi-drop-pseudo'] === '1' &&
        pSpanCap.attrs['data-lexi-drop-paragraph'] === '1' && dropSpan.attrs['data-lexi-drop-letter'] === '1' &&
        !pProse.attrs['data-lexi-drop-paragraph'] && !emLead.attrs['data-lexi-drop-letter'] &&
        !pPubCap.attrs['data-lexi-prose-indent']) {
      pass('R2 CLAMP: marks publisher ::first-letter & inline cap span cleanly, preserves normal leading <em>');
    } else {
      fail('R2 CLAMP: drop-cap marker detection failed', JSON.stringify({
        pubCap: pPubCap.attrs, spanCap: pSpanCap.attrs, dropSpan: dropSpan.attrs
      }));
    }

    // 1c. OFF mode clears drop-cap layout marker and restores indent on previously capped prose
    f.win.lexiApplyTypographyAids(b, { usePublisherStyling: true, dropCapMode: 'OFF', indentEm: 1.5, hangingPunctuation: false, condensePct: 100 });
    if (!pPubCap.attrs['data-lexi-drop-paragraph'] && pPubCap.attrs['data-lexi-drop-pseudo'] === '1' &&
        dropSpan.attrs['data-lexi-drop-letter'] === '1' &&
        pPubCap.attrs['data-lexi-prose-indent'] === '1' && pSpanCap.attrs['data-lexi-prose-indent'] === '1') {
      pass('R2 OFF: suppresses cap markers without deleting glyphs and restores prose indent eligibility');
    } else {
      fail('R2 OFF: drop-cap suppression failed');
    }

    // 1d. ADD mode does not stack second cap on existing publisher drop cap, and reset to ORIGINAL clears all markers
    const fAdd = makeTypoFixture({});
    const b2 = fAdd.doc.body;
    const heading2 = b2.appendChild(new fAdd.Elem('h2')); heading2.addText('Prologue');
    const orn2 = b2.appendChild(new fAdd.Elem('p')); orn2.addText('***');
    const capExisting = b2.appendChild(new fAdd.Elem('p', { _pseudo: { float: 'left', fontSize: '40px' } }));
    capExisting.addText('Already capped.');
    const firstPlain = b2.appendChild(new fAdd.Elem('p')); firstPlain.addText('First plain paragraph.');
    const secondPlain = b2.appendChild(new fAdd.Elem('p')); secondPlain.addText('Second plain paragraph.');
    fAdd.win.lexiApplyTypographyAids(b2, { usePublisherStyling: true, dropCapMode: 'ADD', indentEm: 1.2, hangingPunctuation: false, condensePct: 100 });
    if (!heading2.attrs['data-lexi-drop-add'] && !orn2.attrs['data-lexi-drop-add'] &&
        !capExisting.attrs['data-lexi-drop-add'] && firstPlain.attrs['data-lexi-drop-add'] === '1' &&
        !secondPlain.attrs['data-lexi-drop-add'] && !firstPlain.attrs['data-lexi-prose-indent'] &&
        secondPlain.attrs['data-lexi-prose-indent'] === '1') {
      pass('R2 ADD: targets first plain prose paragraph without stacking on existing publisher cap');
    } else {
      fail('R2 ADD: synthetic drop-cap targeting failed');
    }
    fAdd.win.lexiApplyTypographyAids(b2, { usePublisherStyling: true, dropCapMode: 'ORIGINAL', indentEm: null, hangingPunctuation: false, condensePct: 100 });
    if (!firstPlain.attrs['data-lexi-drop-add'] && !secondPlain.attrs['data-lexi-prose-indent']) {
      pass('R2 ORIGINAL: switching back removes helper-owned markers cleanly');
    } else {
      fail('R2 ORIGINAL: residual markers remained');
    }
  }

  // Test 2: R3 Hanging punctuation (fallback math, non-zero indent, zero vs wide gutter, Condense 75/125, CJK, negative checks, native)
  {
    const f = makeTypoFixture({ nativeHanging: false, activeIndentPx: 0 });
    const b = f.doc.body;
    const pOpen = b.appendChild(new f.Elem('p', { _quoteVisualW: 8 })); pOpen.addText('\u201CHello,\u201D she said.');
    const pAscii = b.appendChild(new f.Elem('p', { _quoteVisualW: 7 })); pAscii.addText('"Indeed."');
    const pCjk = b.appendChild(new f.Elem('p', { _quoteVisualW: 14 })); pCjk.addText('\u300Cこんにちは\u300D');
    const bqQuote = b.appendChild(new f.Elem('blockquote', { _quoteVisualW: 8 })); bqQuote.addText('\u201CA quote.\u201D');
    const pApos = b.appendChild(new f.Elem('p')); pApos.addText("Don't open with middle apostrophe.");
    const pLinkOnly = b.appendChild(new f.Elem('p'));
    const aOnly = pLinkOnly.appendChild(new f.Elem('a', { href: '#x' })); aOnly.addText('\u201CLink\u201D');
    const pCapQuote = b.appendChild(new f.Elem('p', { _pseudo: { float: 'left', fontSize: '42px' }, _quoteVisualW: 8 }));
    pCapQuote.addText('\u201CWhoa');

    // 2a. Fallback with 0 indent and 0 gutter -> negative indent, compensating inline padding
    f.win.lexiApplyTypographyAids(b, { usePublisherStyling: true, dropCapMode: 'ORIGINAL', indentEm: null, hangingPunctuation: true, condensePct: 100 });
    const zeroGutterOk =
      pOpen.attrs['data-lexi-hang-fallback'] === '1' &&
      pOpen.style.getPropertyValue('--lexi-hang-indent') === '-8px' &&
      pOpen.style.getPropertyValue('--lexi-hang-pad') === '8px' &&
      pAscii.attrs['data-lexi-hang-fallback'] === '1' &&
      pCjk.attrs['data-lexi-hang-fallback'] === '1' &&
      bqQuote.attrs['data-lexi-hang-fallback'] === '1' &&
      !pApos.attrs['data-lexi-hang-fallback'] &&
      !pLinkOnly.attrs['data-lexi-hang-fallback'] &&
      !pCapQuote.attrs['data-lexi-hang-fallback'];
    if (zeroGutterOk) pass('R3 fallback (zero gutter, zero indent): compensates padding, covers curly/ASCII/CJK/blockquote, skips mid-apostrophe/link-only/drop-cap');
    else fail('R3 fallback zero-gutter failed', pOpen.style.getPropertyValue('--lexi-hang-indent') + '/' + pOpen.style.getPropertyValue('--lexi-hang-pad'));

    // 2b. Wide gutter (24px body padding) -> no extra paragraph padding needed
    b._comp.paddingLeft = '24px';
    f.win.lexiApplyTypographyAids(b, { usePublisherStyling: true, dropCapMode: 'ORIGINAL', indentEm: null, hangingPunctuation: true, condensePct: 100 });
    if (pOpen.style.getPropertyValue('--lexi-hang-indent') === '-8px' &&
        pOpen.style.getPropertyValue('--lexi-hang-pad') === '0px') {
      pass('R3 fallback (wide gutter): uses negative indent cleanly with zero extra padding');
    } else {
      fail('R3 fallback wide-gutter failed', pOpen.style.getPropertyValue('--lexi-hang-pad'));
    }

    // 2c. Non-zero indent (24px) with Condense 75% (visual quote width 6px / 0.75 = 8px layout width)
    const fCond = makeTypoFixture({ nativeHanging: false, activeIndentPx: 24 });
    const pC = fCond.doc.body.appendChild(new fCond.Elem('p', { _quoteVisualW: 6 }));
    pC.addText('\u201CIndent plus condense.\u201D');
    fCond.win.lexiApplyTypographyAids(fCond.doc.body, { usePublisherStyling: false, dropCapMode: 'ORIGINAL', indentEm: 1.5, hangingPunctuation: true, condensePct: 75 });
    if (pC.attrs['data-lexi-hang-fallback'] === '1' &&
        pC.style.getPropertyValue('--lexi-hang-indent') === '16px' &&
        pC.style.getPropertyValue('--lexi-hang-pad') === '0px') {
      pass('R3 fallback + R1 nonzero indent + 75% Condense converts visual glyph width once to layout px (24 - 8 = 16px)');
    } else {
      fail('R3 nonzero indent + Condense failed', pC.style.getPropertyValue('--lexi-hang-indent') + '/' + pC.style.getPropertyValue('--lexi-hang-pad'));
    }

    // 2d. Turning hangingPunctuation OFF clears fallback properties & attributes
    fCond.win.lexiApplyTypographyAids(fCond.doc.body, { usePublisherStyling: false, dropCapMode: 'ORIGINAL', indentEm: 1.5, hangingPunctuation: false, condensePct: 75 });
    if (!pC.attrs['data-lexi-hang-fallback'] && !pC.style.getPropertyValue('--lexi-hang-indent') && pC.attrs['data-lexi-prose-indent'] === '1') {
      pass('R3 OFF: clears fallback custom properties and restores clean R1 indent');
    } else {
      fail('R3 OFF cleanup failed');
    }

    // 2e. Native forced supported path emits data-lexi-hang-native without fallback CSS vars
    const fNat = makeTypoFixture({ nativeHanging: true, activeIndentPx: 24 });
    const pNat = fNat.doc.body.appendChild(new fNat.Elem('p', { _quoteVisualW: 8 }));
    pNat.addText('\u201CNative.\u201D');
    fNat.win.lexiApplyTypographyAids(fNat.doc.body, { usePublisherStyling: true, dropCapMode: 'ORIGINAL', indentEm: 1.5, hangingPunctuation: true, condensePct: 100 });
    if (pNat.attrs['data-lexi-hang-native'] === '1' && !pNat.attrs['data-lexi-hang-fallback'] && !pNat.style.getPropertyValue('--lexi-hang-indent')) {
      pass('R3 native supported: emits data-lexi-hang-native without mixing fallback vars');
    } else {
      fail('R3 native path failed');
    }
  }
}

function checkFootnoteClassifier(injected) {
  const sandbox = makeContext();
  const byId = new Map();
  let lastFootnoteJson = null;
  let lastBacklinkHref = null;
  let lastInternalHref = null;
  let clickListener = null;

  class MiniEl {
    constructor(tag, attrs = {}, text = '') {
      this.tagName = tag.toUpperCase();
      this.nodeType = 1;
      this.attrs = { ...attrs };
      this.children = [];
      this.parentNode = null;
      this._text = text;
      if (this.attrs.id) byId.set(this.attrs.id, this);
    }
    get childNodes() {
      const nodes = [];
      if (this._text) nodes.push({ nodeType: 3, textContent: this._text });
      for (const c of this.children) nodes.push(c);
      return nodes;
    }
    get textContent() {
      return (this._text || '') + this.children.map(c => c.textContent || '').join('');
    }
    set textContent(v) { this._text = String(v); }
    appendChild(c) { c.parentNode = this; this.children.push(c); return c; }
    getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k) ? this.attrs[k] : null; }
    hasAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k); }
    closest(sel) {
      const parts = sel.split(',').map(s => s.trim().toLowerCase());
      let cur = this;
      while (cur && cur.nodeType === 1) {
        for (const p of parts) {
          if (p.startsWith('#') && cur.attrs.id === p.slice(1)) return cur;
          if (p.startsWith('.') && (cur.attrs.class || '').split(/\s+/).includes(p.slice(1))) return cur;
          if (cur.tagName.toLowerCase() === p) return cur;
        }
        cur = cur.parentNode;
      }
      return null;
    }
    querySelector(sel) {
      const wanted = sel.split(',').map(s => s.trim().toUpperCase());
      for (const c of this.children) {
        if (wanted.includes(c.tagName)) return c;
        const inner = c.querySelector ? c.querySelector(sel) : null;
        if (inner) return inner;
      }
      return null;
    }
    querySelectorAll(sel) {
      const out = [];
      const wanted = sel.split(',').map(s => s.trim().toUpperCase());
      const visit = (n) => {
        for (const c of n.children || []) {
          if (wanted.includes(c.tagName)) out.push(c);
          visit(c);
        }
      };
      visit(this);
      return out;
    }
  }

  sandbox.document.getElementById = id => byId.get(id) || null;
  sandbox.document.addEventListener = (type, fn) => { if (type === 'click') clickListener = fn; };
  sandbox.LexiBridge = {
    onFootnoteLinkClicked: (json) => { lastFootnoteJson = JSON.parse(json); },
    onFootnoteBacklinkClicked: (href) => { lastBacklinkHref = href; },
    onInternalLinkClicked: (href) => { lastInternalHref = href; },
    onExternalLinkClicked: () => {},
    onSentenceTapped: () => {},
    onCenterTapped: () => {}
  };
  vm.runInNewContext(injected, sandbox, { filename: 'footnote-fixture.js' });

  const fnAside = new MiniEl('aside', { id: 'fn1', 'epub:type': 'footnote' });
  const fnP = fnAside.appendChild(new MiniEl('p', {}, 'Footnote body without backlink glyph. '));
  const fnBack = fnP.appendChild(new MiniEl('a', { href: '#ref1', 'epub:type': 'backlink' }, '\u21a9'));

  const multiNoteSec = new MiniEl('section', { 'epub:type': 'footnotes' });
  multiNoteSec.appendChild(new MiniEl('p', { id: 'fn2' }, 'Second note only.'));
  multiNoteSec.appendChild(new MiniEl('p', { id: 'fn3' }, 'Third note should not appear.'));

  const epub2NoteP = new MiniEl('p', { id: 'fn4' }, '4. Unmarked EPUB2 footnote text. ');
  epub2NoteP.appendChild(new MiniEl('a', { href: '#ref4' }, '\u21a9'));

  const imgAside = new MiniEl('aside', { id: 'fn_img', 'epub:type': 'footnote' });
  const imgP = imgAside.appendChild(new MiniEl('p', {}, 'Diagram note '));
  imgP.appendChild(new MiniEl('img', { src: 'fig.png' }));

  const bodyP = new MiniEl('p', { id: 'ref1' }, 'Narrative ');
  const supWrap = bodyP.appendChild(new MiniEl('sup', { class: 'footnote' }));
  const noterefA = supWrap.appendChild(new MiniEl('a', { href: '#fn1', 'epub:type': 'noteref', id: 'r1' }, '1'));

  const epub2Sup = bodyP.appendChild(new MiniEl('sup', { id: 'ref4' }));
  const epub2A = epub2Sup.appendChild(new MiniEl('a', { href: '#fn4' }, '4'));

  const tocNav = new MiniEl('nav', { 'epub:type': 'toc' });
  const tocLink = tocNav.appendChild(new MiniEl('a', { href: 'note-taking.xhtml#sec2' }, '2'));
  const regularSection = new MiniEl('h2', { id: 'sec_ordinary' }, 'Regular Section');
  const ordinaryAnchor = bodyP.appendChild(new MiniEl('a', { href: '#sec_ordinary' }, '1'));
  const otherNoteAside = new MiniEl('aside', { id: 'fn_other', 'epub:type': 'footnote' });
  const insideNoteLink = otherNoteAside.appendChild(new MiniEl('a', { href: 'ch02.xhtml#part1' }, 'See Chapter 2'));

  const crossRefSup = bodyP.appendChild(new MiniEl('sup', {}));
  const crossRef = crossRefSup.appendChild(new MiniEl('a', { href: 'notes.xhtml#en9' }, '9'));

  const a1 = sandbox.window.lexiClassifyLocalLink(noterefA, '#fn1', '#fn1');
  if (a1.kind === 'note' && a1.sameDocResolved && a1.bodyText === 'Footnote body without backlink glyph.' && a1.originAnchorId === 'r1') {
    pass('R5 JS classifier: sup.footnote a[epub:type=noteref] resolves target note and strips backlink');
  } else {
    fail('R5 noteref classification failed', JSON.stringify(a1));
  }

  const a2 = sandbox.window.lexiClassifyLocalLink(epub2A, '#fn4', '#fn4');
  if (a2.kind === 'note' && a2.bodyText === '4. Unmarked EPUB2 footnote text.') {
    pass('R5 JS classifier: EPUB2 sup unmarked marker resolves credible numbered note');
  } else {
    fail('R5 EPUB2 classification failed', JSON.stringify(a2));
  }

  const aMulti = sandbox.window.lexiClassifyLocalLink(
    new MiniEl('a', { href: '#fn2', 'epub:type': 'noteref' }, '2'), '#fn2', '#fn2'
  );
  if (aMulti.kind === 'note' && aMulti.bodyText === 'Second note only.' && !aMulti.bodyText.includes('Third note')) {
    pass('R5 JS classifier: extracts only matching note from multi-note section');
  } else {
    fail('R5 single note isolation failed', JSON.stringify(aMulti));
  }

  const aImg = sandbox.window.lexiClassifyLocalLink(
    new MiniEl('a', { href: '#fn_img', 'epub:type': 'noteref' }, 'img'), '#fn_img', '#fn_img'
  );
  if (aImg.kind === 'note' && aImg.isComplex === true) {
    pass('R5 JS classifier: flags complex image note cleanly');
  } else {
    fail('R5 complex note flag failed', JSON.stringify(aImg));
  }

  const aCross = sandbox.window.lexiClassifyLocalLink(crossRef, 'notes.xhtml#en9', 'https://appassets.androidplatform.net/epub/OEBPS/notes.xhtml#en9');
  if (aCross.kind === 'note' && aCross.sameDocResolved === false && aCross.targetAnchor === 'en9') {
    pass('R5 JS classifier: cross-document endnote emits deferred lookup payload');
  } else {
    fail('R5 cross-doc endnote failed', JSON.stringify(aCross));
  }

  const aBack = sandbox.window.lexiClassifyLocalLink(fnBack, '#ref1', '#ref1');
  if (aBack.kind === 'noteBacklink') {
    pass('R5 JS classifier: explicit backlink inside footnote classified as noteBacklink');
  } else {
    fail('R5 backlink failed', JSON.stringify(aBack));
  }

  const aToc = sandbox.window.lexiClassifyLocalLink(tocLink, 'note-taking.xhtml#sec2', 'note-taking.xhtml#sec2');
  const aOrd = sandbox.window.lexiClassifyLocalLink(ordinaryAnchor, '#sec_ordinary', '#sec_ordinary');
  const aInNote = sandbox.window.lexiClassifyLocalLink(insideNoteLink, 'ch02.xhtml#part1', 'ch02.xhtml#part1');
  if (aToc.kind === 'internal' && aOrd.kind === 'internal' && aInNote.kind === 'internal') {
    pass('R5 JS classifier: TOC link, non-note body anchor, and ordinary link inside note remain internal');
  } else {
    fail('R5 non-note exclusion failed', JSON.stringify({ aToc, aOrd, aInNote }));
  }

  // Click handler guards: stage/clone clicks ignored; live footnote calls LexiBridge.onFootnoteLinkClicked
  const turnStage = new MiniEl('div', { id: 'lexi-turn-stage' });
  const clonedA = turnStage.appendChild(new MiniEl('a', { href: '#fn1', 'epub:type': 'noteref' }, '1'));
  lastFootnoteJson = null;
  clickListener({ target: clonedA, preventDefault: () => {}, stopPropagation: () => {} });
  if (lastFootnoteJson === null) {
    pass('R5 click guard: #lexi-turn-stage clones ignored cleanly');
  } else {
    fail('R5 click guard leaked clone click');
  }
  clickListener({ target: noterefA, preventDefault: () => {}, stopPropagation: () => {} });
  if (lastFootnoteJson && lastFootnoteJson.kind === 'note') {
    pass('R5 click dispatch: routes live footnote click through LexiBridge.onFootnoteLinkClicked');
  } else {
    fail('R5 click dispatch failed');
  }
}

// -------------------------------------------------------------------- main

try {
  checkPublisherFonts();
  checkTypographyAids();
  const layoutSource=fs.readFileSync(path.join(root,'app/src/main/assets/paged-engine.js'),'utf8');
  if(layoutSource.includes('prevPageW !== S.pageW || S.neighborLayoutDirty') &&
     layoutSource.includes('global.lexiApplyReadingAidsTo(probe,global.__lexiReadingAids.bionic,global.__lexiReadingAids.firstWord)'))
    pass('previous chapter measurement refreshes on typography changes even at same viewport width');
  else fail('previous chapter layout parity');
  const injected = extractInjectedReaderJs();
  checkParses('injected reader JS', injected);
  const win = loadReader(injected);
  checkFootnoteClassifier(injected);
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
  checkModeHandoffAnchor();
  checkReaderExitViewport();
  checkPagedResumeBridge();
  checkPagedTtsFollow();

  checkParses('paged-engine.js', read('app/src/main/assets/paged-engine.js'));
  const engine = read('app/src/main/assets/paged-engine.js');
  checkPagedTurnLifecycle(engine);
  checkScrollTypographyAnchor();
  checkReadingAids();
  checkAnnotationStyles(injected);
  checkTapZones(win);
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
