// Optional real Chromium layout smoke test. Run with CHROME_BIN=/path/to/chrome-headless-shell.
// CI doesn't need a browser download. Fixtures contain synthetic prose only.
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { spawnSync } from 'node:child_process';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';

const binary=process.env.CHROME_BIN;
if(!binary) {console.error('Set CHROME_BIN to a locally installed Chrome / Chrome headless shell.');process.exit(2);}
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const engine=fs.readFileSync(path.join(root,'app/src/main/assets/paged-engine.js'),'utf8');
const tmp=fs.mkdtempSync(path.join(os.tmpdir(),'lexi-layout-'));
try{
  const prose=Array.from({length:120},(_,i)=>'<p><span class="lexi-s" data-idx="'+i+'">Paragraph '+i+': '+('A realistic reading sentence with several words for pagination. '.repeat(5))+'</span></p>').join('');
  const test=`
window.addEventListener('load',()=>setTimeout(()=>{
 const api=window.LexiPaged;
 api.configure({marginPx:20,marginLeftPx:12,marginRightPx:36,marginTopPx:20,marginBottomPx:40,wideSpread:true,pageAnimation:"NONE"});
 api.recalc(0);
 const state=api.getState(), w=document.documentElement.clientWidth, css=getComputedStyle(document.body);
 const spans=Array.from(document.querySelectorAll('.lexi-s'));
 const origins=[...new Set(spans.flatMap(s=>Array.from(s.getClientRects())).filter(r=>r.left>=0&&r.left<w&&r.top<innerHeight).map(r=>Math.round(r.left*10)/10))];
 const old=spans.map(s=>s.getClientRects()[0].left);
 api.goToPage(1,false);
 const translated=spans.every((s,i)=>Math.abs(old[i]-s.getClientRects()[0].left-w)<1);
 api.goToPage(state.total-1,false);
 const lastVisible=spans.some(s=>Array.from(s.getClientRects()).some(r=>r.left<w&&r.right>0&&r.top<innerHeight&&r.bottom>0));
 const expected=w>=660?2:1;
 const result={width:w,columns:origins.length,columnWidth:css.columnWidth,gap:css.columnGap,origins,translated,lastVisible,
 ok:state.pageW===w&&translated&&lastVisible&&origins.length===expected&&Math.abs((parseFloat(css.columnWidth)+parseFloat(css.columnGap))*expected-w)<1&&scrollX===0&&scrollY===0};
 // Also verify universal Condense at 75% and 125% keeps pageW === w, exact visual transform, and media counter-scale
 for (const pct of [75, 125]) {
   api.setCondensePct(pct);
   api.goToPage(0, false);
   const cs = getComputedStyle(document.body);
   const st = api.getState();
   const s = pct / 100;
   const colSum = (parseFloat(cs.columnWidth) + parseFloat(cs.columnGap)) * expected * s;
   if (st.pageW !== w || Math.abs(colSum - w) > 1.5 || scrollX !== 0 || scrollY !== 0) {
     result.ok = false;
     result['condense_' + pct] = { pageW: st.pageW, colSum, scrollX, scrollY };
   }
 }
 api.setCondensePct(100);
 const node=document.createElement('pre');node.id='lexi-layout-result';node.textContent=JSON.stringify(result);document.documentElement.appendChild(node);
},200));`;
  const file=path.join(tmp,'layout.html');
  fs.writeFileSync(file,'<!doctype html><html><head><meta charset="utf-8"><style>html,body{font:20px/1.5 serif}p{margin:0 0 10px}</style></head><body>'+prose+'<script>'+engine+'</script><script>'+test+'</script></body></html>');
  for(const width of [390,801,1024]){
    const options=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size='+width+',600','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-'+width)];
    // Some isolated test containers cannot start Chromium's nested sandbox. Only
    // opt in for this self-generated offline fixture (never untrusted EPUBs/sites).
    if(process.env.CHROME_TEST_NO_SANDBOX==='1')options.push('--no-sandbox');
    const r=spawnSync(binary,[...options,'file://'+file],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
    assert.equal(r.status,0,r.error?.message||r.stderr?.slice(-500));
    const match=r.stdout.match(/<pre id="lexi-layout-result">([^<]+)<\/pre>/);
    assert.ok(match,'Missing rendered browser result');
    const result=JSON.parse(match[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
    assert.equal(result.width,width);assert.ok(result.ok,JSON.stringify(result));
    console.log('OK',JSON.stringify(result));
  }
  // Measured compatibility repair against actual layout, not a fake DOM.
  // A fixed minimum larger than the column must yield to the available width
  // while preserving the precise authored declaration for Flow.
  const compatibilityFile=path.join(tmp,'compat-minwidth.html');
  const compatibilityTest=`
window.addEventListener('load',()=>setTimeout(()=>{
  const api=window.LexiPaged;
  api.configure({marginPx:20,pageAnimation:'CURL_SHADOW'});
  api.recalc(0);
  const wide=document.getElementById('wide');
  const width=wide.getBoundingClientRect().width;
  const state=api.getState();
  const actualFixed=wide.style.getPropertyValue('min-width')==='0px' &&
    wide.style.getPropertyPriority('min-width')==='important' &&
    width<=window.innerWidth-40+4 && state.compatibility.corrections===1;
  api.flip(1);
  const realStrip=!document.getElementById('lexi-turn-stage');
  api.recalc(0);
  api.setEnabled(false);
  const restored=wide.style.getPropertyValue('min-width')==='960px' &&
    wide.style.getPropertyPriority('min-width')==='important';
  const out=document.createElement('pre');out.id='lexi-compat-result';
  out.textContent=JSON.stringify({width,state,actualFixed,realStrip,restored,ok:actualFixed&&realStrip&&restored});
  document.documentElement.appendChild(out);
},200));`;
  fs.writeFileSync(compatibilityFile,'<!doctype html><html><head><meta charset="utf-8"><style>body{font:20px/1.5 serif}</style></head><body><div id="wide" style="min-width:960px!important;max-width:100%!important;border:1px solid #333"><p>Original synthetic fixed-minimum panel.</p></div>'+prose+'<script>'+engine+'</script><script>'+compatibilityTest+'</script></body></html>');
  const compatibilityOptions=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=801,600','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-compatibility')];
  if(process.env.CHROME_TEST_NO_SANDBOX==='1')compatibilityOptions.push('--no-sandbox');
  const compatible=spawnSync(binary,[...compatibilityOptions,'file://'+compatibilityFile],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
  assert.equal(compatible.status,0,compatible.error?.message||compatible.stderr?.slice(-500));
  const compatibilityMatch=compatible.stdout.match(/<pre id="lexi-compat-result">([^<]+)<\/pre>/);
  assert.ok(compatibilityMatch,'Missing rendered compatibility result');
  const compatibilityResult=JSON.parse(compatibilityMatch[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
  assert.ok(compatibilityResult.ok,JSON.stringify(compatibilityResult));
  console.log('OK measured compatibility',JSON.stringify(compatibilityResult));

  // Real CSSOM mapping: including nested rules, explicit inline style and restoration.
  const fontScript=fs.readFileSync(path.join(root,'app/src/main/assets/reader-publisher-fonts.js'),'utf8');
  const fontFile=path.join(tmp,'publisher-fonts.html');
  fs.writeFileSync(fontFile,'<!doctype html><html><head><style id="publisher">@font-face{font-family:"Book Serif";src:local("serif")}p{font-family:"Book Serif", serif;color:rgb(1,2,3)!important} @media(min-width:1px){h2{font-family:"Book Serif"}}.other{font-family:monospace}</style><style id="lexi-theme-style">.internal{font-family:"Book Serif"}</style></head><body><p id="a">Story text</p><h2 id="b">Heading</h2><div id="c" style="font-family:Book Serif!important">Inline</div><div id="d" class="other">Other</div><div id="e" class="internal">Internal</div><script>'+fontScript+'</script><script>'+
    `const family=id=>getComputedStyle(document.getElementById(id)).fontFamily;
      const a=document.getElementById('a'),c=document.getElementById('c');
      const before=['a','b','c','d','e'].map(family);
      const originalFace=document.getElementById('publisher').sheet.cssRules[0].style.fontFamily;
      const map=[{family:'book serif',stack:'sans-serif'}];
      const applied=window.lexiApplyPublisherFonts(map);
      const after=['a','b','c','d','e'].map(family);
      const same=window.lexiApplyPublisherFonts(map)===false;
      const faceUnchanged=document.getElementById('publisher').sheet.cssRules[0].style.fontFamily===originalFace;
      const clone=document.createElement('div');clone.innerHTML='<span style="font-family:Book Serif">Neighbor</span>';
      window.lexiApplyPublisherFontsTo(clone);
      const neighbor=clone.firstChild.style.fontFamily;
      const priority=c.style.getPropertyPriority('font-family'),color=getComputedStyle(a).color;
      window.lexiApplyPublisherFonts([]);
      const restored=['a','b','c','d','e'].map(family);
      const result={before,after,restored,applied,same,priority,neighbor,faceUnchanged,color,
        ok:applied&&same&&faceUnchanged&&after.slice(0,3).every(x=>x==='sans-serif')&&
        after[3]===before[3]&&after[4]===before[4]&&JSON.stringify(restored)===JSON.stringify(before)&&
        priority==='important'&&neighbor==='sans-serif'&&color==='rgb(1, 2, 3)'};
      const out=document.createElement('pre');out.id='lexi-font-result';out.textContent=JSON.stringify(result);document.body.appendChild(out);
    </script></body></html>`);
  const options=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=801,600','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-fonts')];
  if(process.env.CHROME_TEST_NO_SANDBOX==='1')options.push('--no-sandbox');
  const mapped=spawnSync(binary,[...options,'file://'+fontFile],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
  assert.equal(mapped.status,0,mapped.error?.message||mapped.stderr?.slice(-500));
  const fontMatch=mapped.stdout.match(/<pre id="lexi-font-result">([^<]+)<\/pre>/);
  assert.ok(fontMatch,'Missing rendered CSSOM font test');
  const fontResult=JSON.parse(fontMatch[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
  assert.ok(fontResult.ok,JSON.stringify(fontResult));
  console.log('OK publisher CSSOM',JSON.stringify(fontResult));

  // Phase 1: Synthetic illustrated character-card table layout in real Chromium.
  // Verifies auto-layout card keeps picture cell expanded inside column/card bounds,
  // author-fixed table keeps table-layout:fixed, page-1 graphic does not bleed onto
  // subsequent pages, markers stay unique across forward/backward turns, and Condense
  // 75/100/125 + light/dark + Flow restoration behave cleanly.
  const compatJs = fs.readFileSync(path.join(root, 'app/src/main/assets/reader-compatibility.js'), 'utf8');
  const fixtureHtml = fs.readFileSync(path.join(root, 'tools/fixtures/phase1-illustrated-cards.html'), 'utf8');
  const cardTestScript = `
window.addEventListener('load', () => setTimeout(() => {
  const results = { ok: true, checks: [] };
  const record = (name, ok, detail) => {
    results.checks.push({ name, ok, detail });
    if (!ok) results.ok = false;
  };
  const card = document.getElementById('card-intro');
  const cardTable = card.querySelector('table');
  const img = document.getElementById('chibi-img');
  const picCell = img.parentElement;
  const fixedTable = document.getElementById('author-fixed-table');
  const wideTable = document.getElementById('wide-data-table');
  const markers = Array.from(document.querySelectorAll('.marker'));
  const w = document.documentElement.clientWidth;

  // Flow baseline check (before enabling Paged engine)
  const flowCardLayout = getComputedStyle(cardTable).tableLayout;
  const flowFixedLayout = getComputedStyle(fixedTable).tableLayout;
  record('flow-layouts', flowCardLayout === 'auto' && flowFixedLayout === 'fixed', { flowCardLayout, flowFixedLayout });
  const flowCardR = card.getBoundingClientRect();
  const flowImgR = img.getBoundingClientRect();
  record('flow-img-in-card', flowImgR.right <= flowCardR.right + 1.5 && flowImgR.left >= flowCardR.left - 1.5, { flowImgR, flowCardR });

  // Paged checks across Condense 75 / 100 / 125 and light / dark
  const api = window.LexiPaged;
  api.configure({ marginPx: 20, wideSpread: true, pageAnimation: 'NONE' });
  for (const dark of [false, true]) {
    document.body.classList.toggle('synthetic-dark', dark);
    for (const pct of [100, 75, 125]) {
      api.setCondensePct(pct);
      api.recalc(0);
      const st = api.getState();
      const cardLayout = getComputedStyle(cardTable).tableLayout;
      const fixedLayout = getComputedStyle(fixedTable).tableLayout;
      const cardR = card.getBoundingClientRect();
      const picR = picCell.getBoundingClientRect();
      const imgR = img.getBoundingClientRect();
      const colMaxRight = st.total > 0 && w >= 660 ? (w / 2) + 2 : w - 18;
      const inCard = imgR.right <= cardR.right + 2 && imgR.left >= cardR.left - 2 && imgR.right <= picR.right + 2;
      const inCol = cardR.right <= colMaxRight + 2 && imgR.right <= colMaxRight + 2;
      const wideR = wideTable.getBoundingClientRect();
      const wideFits = wideR.width <= w + 2;
      record('paged-' + (dark ? 'dark' : 'light') + '-c' + pct,
        cardLayout === 'auto' && fixedLayout === 'fixed' && inCard && inCol && wideFits,
        { cardLayout, fixedLayout, inCard, inCol, wideFits, total: st.total, compat: st.compatibility, imgW: imgR.width, picW: picR.width, cardR, imgR });

      // Forward traversal: verify page-1 image is not visible on page >= 1 when multi-page
      if (st.total > 1) {
        api.goToPage(1, false);
        const imgP1 = img.getBoundingClientRect();
        const imgOffPage1 = imgP1.right <= 2 || imgP1.left >= w - 2;
        api.goToPage(0, false);
        const imgBack = img.getBoundingClientRect();
        const imgBackOnP0 = imgBack.right > 2 && imgBack.left < w - 2;
        const uniqueMarkers = new Set(markers.map(m => m.getAttribute('data-m'))).size === markers.length;
        record('nav-' + (dark ? 'dark' : 'light') + '-c' + pct, imgOffPage1 && imgBackOnP0 && uniqueMarkers,
          { imgOffPage1, imgBackOnP0, uniqueMarkers, imgP1Left: imgP1.left, imgP1Right: imgP1.right });
      }
    }
  }
  api.setCondensePct(100);
  document.body.classList.remove('synthetic-dark');
  api.setEnabled(false);
  const restoredHscroll = wideTable.hasAttribute('data-lexi-hscroll');
  record('flow-restore', !restoredHscroll && getComputedStyle(cardTable).tableLayout === 'auto' &&
    getComputedStyle(fixedTable).tableLayout === 'fixed', { restoredHscroll });

  const out = document.createElement('pre');
  out.id = 'lexi-phase1-result';
  out.textContent = JSON.stringify(results);
  document.documentElement.appendChild(out);
}, 200));`;
  const cardFile = path.join(tmp, 'phase1-cards.html');
  const injectedFixture = fixtureHtml.replace(
    '</body>',
    '<script>' + compatJs + '</script><script>' + engine + '</script><script>' + cardTestScript + '</script></body>'
  );
  fs.writeFileSync(cardFile, injectedFixture);
  for (const vp of [[390, 800], [600, 900], [844, 390], [1024, 700]]) {
    const [vw, vh] = vp;
    const cardOpts = ['--headless', '--disable-gpu', '--disable-background-networking', '--disable-dev-shm-usage',
      '--window-size=' + vw + ',' + vh, '--virtual-time-budget=4000', '--dump-dom',
      '--user-data-dir=' + path.join(tmp, 'profile-phase1-' + vw + 'x' + vh)];
    if (process.env.CHROME_TEST_NO_SANDBOX === '1') cardOpts.push('--no-sandbox');
    const cr = spawnSync(binary, [...cardOpts, 'file://' + cardFile], { encoding: 'utf8', timeout: 30000, maxBuffer: 4 * 1024 * 1024 });
    assert.equal(cr.status, 0, cr.error?.message || cr.stderr?.slice(-500));
    const cardMatch = cr.stdout.match(/<pre id="lexi-phase1-result">([^<]+)<\/pre>/);
    assert.ok(cardMatch, 'Missing rendered Phase 1 card result for ' + vw + 'x' + vh);
    const cardResult = JSON.parse(cardMatch[1].replaceAll('&quot;', '"').replaceAll('&amp;', '&'));
    assert.ok(cardResult.ok, 'Phase 1 card failed at ' + vw + 'x' + vh + ': ' + JSON.stringify(cardResult));
    console.log('OK phase1-cards ' + vw + 'x' + vh, JSON.stringify({ checks: cardResult.checks.length }));
  }
}finally{fs.rmSync(tmp,{recursive:true,force:true});}
