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

  // A realistic interaction missing from the original stress EPUB: auto-layout
  // table with a 1% image cell and a fixed-size, unclamped publisher illustration.
  // The image must remain inside the table/card rather than paint into page 2.
  // This is synthetic content; the original EPUB fixtures remain untouched.
  const cardFile=path.join(tmp,'compat-illustrated-table.html');
  const mascot='data:image/svg+xml,'+encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="72" height="109"><rect width="72" height="109" fill="#8c66b8"/></svg>');
  const cardCss='body{font:20px/1.45 serif}.sys{position:relative;margin:1.1em 0;padding:12px 16px;border:1px solid #79669b}.sys.card{break-inside:avoid;page-break-inside:avoid}.sys.card table{width:100%;border-collapse:collapse;margin:0}.sys.card td{vertical-align:middle;padding:0;text-align:left}.sys.card td.pic{width:1%}.sys.intro td.pic{padding-left:.8em}.sys.intro td.pic img{display:block;margin-left:auto;width:5.2em!important;max-width:none!important;height:auto!important}';
  const cardMarkup='<div class="sys card intro" id="card"><table id="card-table"><tr><td class="txt">Synthetic character<br>Profile details</td><td class="pic" id="picture-cell"><img id="mascot" alt="Synthetic illustration" width="72" height="109" src="'+mascot+'"></td></tr></table></div><table id="author-fixed" style="table-layout:fixed;width:100%"><tr><td>Explicit publisher fixed layout</td></tr></table>';
  const cardTest=`
window.addEventListener('load',()=>setTimeout(()=>{
  const api=window.LexiPaged;
  api.configure({marginPx:20,condensePct:100,wideSpread:false,pageAnimation:'NONE'});
  api.recalc(0);
  const table=document.getElementById('card-table'), card=document.getElementById('card');
  const cell=document.getElementById('picture-cell'), img=document.getElementById('mascot');
  const cr=card.getBoundingClientRect(), ir=img.getBoundingClientRect(), tr=table.getBoundingClientRect(), pr=cell.getBoundingClientRect();
  const state=api.getState();
  const inside=img.complete&&img.naturalWidth>0&&ir.width>20&&
    ir.left>=pr.left-2&&ir.right<=pr.right+2&&ir.right<=tr.right+2&&ir.right<=cr.right+2;
  const defaultAuto=getComputedStyle(table).tableLayout==='auto';
  const explicitFixed=getComputedStyle(document.getElementById('author-fixed')).tableLayout==='fixed';
  api.goToPage(1,false);
  const noSpill=img.getBoundingClientRect().right<=2;
  api.setEnabled(false);
  const restored=getComputedStyle(table).tableLayout==='auto'&&table.style.getPropertyValue('table-layout')==='';
  const result={inside,defaultAuto,explicitFixed,noSpill,restored,pageCount:state.total,
    imageRight:ir.right,cellRight:pr.right,tableRight:tr.right,cardRight:cr.right,
    ok:inside&&defaultAuto&&explicitFixed&&noSpill&&restored&&state.total>1};
  const out=document.createElement('pre');out.id='lexi-card-result';
  out.textContent=JSON.stringify(result);document.documentElement.appendChild(out);
},200));`;
  fs.writeFileSync(cardFile,'<!doctype html><html><head><meta charset="utf-8"><style>'+cardCss+'</style></head><body>'+cardMarkup+prose+'<script>'+engine+'</script><script>'+cardTest+'</script></body></html>');
  for(const width of [390,801]){
    const cardOptions=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size='+width+',800','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-card-'+width)];
    if(process.env.CHROME_TEST_NO_SANDBOX==='1')cardOptions.push('--no-sandbox');
    const cardRun=spawnSync(binary,[...cardOptions,'file://'+cardFile],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
    assert.equal(cardRun.status,0,cardRun.error?.message||cardRun.stderr?.slice(-500));
    const cardMatch=cardRun.stdout.match(/<pre id="lexi-card-result">([^<]+)<\/pre>/);
    assert.ok(cardMatch,'Missing illustrated table browser result');
    const cardResult=JSON.parse(cardMatch[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
    assert.ok(cardResult.ok,JSON.stringify(cardResult));
    console.log('OK illustrated publisher table',width,JSON.stringify(cardResult));
  }

  // Check actual illustrated page geometry and the selected renderer, not
  // just the stage's presence or reported settings. Local PNG is deliberately
  // a tiny non-animated image; real book assets are private and unchanged.
  const stillFile=path.join(tmp,'still.png');
  fs.writeFileSync(stillFile,Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aK5sAAAAASUVORK5CYII=','base64'));
  const stillMarkup=cardMarkup.replace(mascot,'still.png');
  const animatedFile=path.join(tmp,'illustrated-turn.html');
  const animatedTest=`
window.addEventListener('load',()=>setTimeout(()=>{
  const api=window.LexiPaged;
  api.configure({marginPx:20,condensePct:100,wideSpread:false,pageAnimation:'CURL_SHADOW',speedMs:300});
  api.recalc(0);
  function attempt(retried){
    api.flip(1);
    const state=api.getState(), stage=document.getElementById('lexi-turn-stage');
    const front=stage&&stage.querySelector('[data-lexi-layer="front"]');
    const flap=stage&&stage.querySelector('[data-lexi-layer="flap"]');
    const curl=!!(stage&&stage.classList.contains('lexi-on')&&front&&flap&&
      front.style.clipPath.includes('polygon')&&flap.style.display==='block');
    if (!curl&&!retried) {
      // A cold, unverified copy may be deferred; allow the hidden stage a
      // chance to decode before explicitly retrying. Never accept the
      // fallback itself as a successful Curl rendering.
      api.goToPage(0,false);
      setTimeout(()=>attempt(true),300);
      return;
    }
    const result={state,curl,ok:curl&&state.lastTurnRenderer&&
      state.lastTurnRenderer.selected==='CURL_SHADOW'&&state.lastTurnRenderer.effective==='CURL_SHADOW'};
    const out=document.createElement('pre');out.id='lexi-illustrated-turn-result';
    out.textContent=JSON.stringify(result);document.documentElement.appendChild(out);
  }
  setTimeout(()=>attempt(false),400);
},200));`;
  fs.writeFileSync(animatedFile,'<!doctype html><html><head><meta charset="utf-8"><style>'+cardCss+'</style></head><body>'+stillMarkup+prose+'<script>'+engine+'</script><script>'+animatedTest+'</script></body></html>');
  const animatedOptions=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=390,800','--virtual-time-budget=4000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-illustrated-turn')];
  if(process.env.CHROME_TEST_NO_SANDBOX==='1')animatedOptions.push('--no-sandbox');
  const animatedRun=spawnSync(binary,[...animatedOptions,'file://'+animatedFile],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
  assert.equal(animatedRun.status,0,animatedRun.error?.message||animatedRun.stderr?.slice(-500));
  const animatedMatch=animatedRun.stdout.match(/<pre id="lexi-illustrated-turn-result">([^<]+)<\/pre>/);
  assert.ok(animatedMatch,'Missing illustrated turn browser result');
  const animatedResult=JSON.parse(animatedMatch[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
  assert.ok(animatedResult.ok,JSON.stringify(animatedResult));
  console.log('OK illustrated Curl rendering',JSON.stringify(animatedResult));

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
}finally{fs.rmSync(tmp,{recursive:true,force:true});}
