/** Optional real Chromium proof for native stage/commit and colored fragments.
 * This is DOM geometry, not an Android WebView bitmap capture.
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
const bin = process.env.CHROME_BIN;
if (!bin) throw new Error('Set CHROME_BIN to a local Chrome/headless shell');
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const engine = fs.readFileSync(path.join(root, 'app/src/main/assets/paged-engine.js'), 'utf8');
const compat = fs.readFileSync(path.join(root, 'app/src/main/assets/reader-compatibility.js'), 'utf8');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'lexi-native-proof-'));
try {
  const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="lexi-chapter-load" content="42">
<style>body{font:20px/1.5 serif;background:#f0e6d3;color:#423c34}
#notes{break-before:column;min-height:110px;background:linear-gradient(rgb(32,32,24),rgb(48,42,32));color:white;padding:8px}</style>
</head><body><p>Source page one has enough ordinary text to create a line anchor.</p><p>Another paragraph tests ordinary text line coordinates.</p><p>A third paragraph ensures multiple visible line starts can be checked.</p><div id="notes"><p>Footnote test A.</p><p>Footnote test B.</p></div>
<script>window.__lexiPagedMode=true;window.count=0;window.LexiBridge={onPageTurnCommitted(){count++},onPagedPositionChanged(){}};</script>
<script>${compat}</script><script>${engine}</script>
<script>window.addEventListener('load',()=>setTimeout(()=>{
const api=window.LexiPaged; api.configure({marginPx:20,pageAnimation:'CURL_SHADOW'}); api.recalc(0);api.setNativeCompositorEnabled(true);
const info=JSON.parse(api.getNativeTurnInfo(1));
const sourceTextProof=info.captureProof.textAnchors;
const staged=api.stageNativeTarget(1,info.layoutRevision,1,0);
const before=getComputedStyle(document.body).transform;
const proof=JSON.parse(api.getNativeCaptureProof());
const note= document.querySelector('#notes').getBoundingClientRect();
api.recalc(); window.dispatchEvent(new Event('scroll'));
const stable=before===getComputedStyle(document.body).transform && api.getState().layoutRevision===info.layoutRevision;
const origin=api.getState().page===0;
const accepted=api.commitNativeTarget(1,info.layoutRevision,1,0);
const duplicate=api.commitNativeTarget(1,info.layoutRevision,1,0);
const painted=JSON.parse(api.getNativeCaptureProof());
const correct=sourceTextProof.length>=3&&sourceTextProof.every(a=>a.l>=0&&a.l<0.35&&a.b>a.t)&&staged&&proof.positioned&&proof.page===1&&proof.sequence===1&&proof.boxes.length>0&&proof.boxes.some(b=>b.rgb===0x202018&&(b.b-b.t)>0.10)&&note.height>100&&stable&&origin&&accepted&&!duplicate&&count===1&&painted.positioned&&painted.page===1&&painted.sequence===0;
const out=document.createElement('pre');out.id='native-result';out.textContent=JSON.stringify({correct,info,proof,sourceTextProof,stable,origin,accepted,duplicate,count,painted,noteH:note.height});document.documentElement.appendChild(out);
},100));</script></body></html>`;
  const f = path.join(tmp,'fixture.html'); fs.writeFileSync(f,html);
  const args = ['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=390,800','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile')];
  if(process.env.CHROME_TEST_NO_SANDBOX==='1') args.push('--no-sandbox');
  const r=spawnSync(bin,[...args,'file://'+f],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
  assert.equal(r.status,0,r.error?.message||r.stderr?.slice(-500));
  const m=r.stdout.match(/<pre id="native-result">([^<]+)<\/pre>/);assert.ok(m,'missing native capture proof');
  const result=JSON.parse(m[1].replaceAll('&quot;','"').replaceAll('&amp;','&'));
  assert.ok(result.correct,JSON.stringify(result));
  console.log('PASS: actual Chromium text anchors, gradient geometry, staged transform, deferred reflow, exactly-once commit',JSON.stringify({noteH:result.noteH,box:result.proof.boxes[0],page:result.painted.page}));
}finally{fs.rmSync(tmp,{recursive:true,force:true});}
