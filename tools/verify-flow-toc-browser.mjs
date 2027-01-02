// Optional offline Chromium regression. CHROME_BIN=/path/to/chrome-headless-shell
// LEXI_TOC_EPUB=/path/to/source.epub additionally checks actual publisher rules,
// extracted into a new inert fixture with synthetic link labels (no book scripts).
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
const binary = process.env.CHROME_BIN;
if (!binary) throw new Error('Set CHROME_BIN to a local Chrome/headless shell');
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const compat = fs.readFileSync(path.join(root, 'app/src/main/assets/reader-compatibility.js'), 'utf8');
const kotlin = fs.readFileSync(path.join(root, 'app/src/main/java/com/example/ui/components/EpubWebView.kt'), 'utf8');
assert.match(kotlin, /flowTocMarginLeftPx = margins\.left/);
assert.match(kotlin, /flowTocMarginRightPx = margins\.right/);
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'lexi-toc-layout-'));
const list = '<ol class="toc-list"><li><a href="#a">1. Synthetic chapter</a><ol><li><a href="#b">1.1 Nested chapter</a></li></ol></li><li><a href="#c">2. Another chapter</a></li></ol>';
const css = 'body{margin:0 5%!important;padding:1.2em 0 2em 0!important}body.toc{padding:2em 0 2.5em 0!important}ol.toc-list{padding:0;margin:0;list-style-type:none}ol.toc-list li{line-height:1.4;text-indent:0} ol.toc-list ol{padding-left:23px!important}';
const theme = 'html{margin:0!important;padding:0!important;box-sizing:border-box!important;overflow-x:hidden!important}body{margin:0!important;padding:14px 20px 64px 20px!important;box-sizing:border-box!important;overflow-x:hidden!important}';
const cfg = '{flowTocMarginLeftPx:28,flowTocMarginRightPx:37,isPaged:false}';
const common = `
const root=document.body, list=document.querySelector('.toc-list'), first=list.querySelector('a'), nested=list.querySelector('li ol a');
const nav=document.querySelector('nav');
const geom=()=>{const shallow=first.getBoundingClientRect(), deep=nested.getBoundingClientRect(), body=getComputedStyle(root), container=getComputedStyle(nav||root);return {
 left:shallow.left,nestedDelta:deep.left-shallow.left,
 padLeft:parseFloat(container.paddingLeft),padRight:parseFloat(container.paddingRight),
 top:parseFloat(container.paddingTop),bottom:parseFloat(container.paddingBottom),
 bodyLeft:parseFloat(body.paddingLeft),right:(nav||root).getBoundingClientRect().right,
 scroll:document.documentElement.scrollWidth
}};
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
const before=geom();
LexiCompat.apply(${cfg});
const after=geom();
LexiCompat.apply(${cfg});
const repeated=geom();
LexiCompat.apply({flowTocMarginLeftPx:0,flowTocMarginRightPx:0,isPaged:false});
const min=geom();
LexiCompat.apply({flowTocMarginLeftPx:28,flowTocMarginRightPx:37,isPaged:true});
const paged=geom();
LexiCompat.restore();
const restored=geom();
`;
function run(name, bodyAttributes, markup, publisherCss, predicate, otherTheme = theme) {
  const file=path.join(tmp,name+'.html');
  const script=common+`
const ok = (${predicate});
const out=document.createElement('pre');out.id='result';out.textContent=JSON.stringify({ok,before,after,repeated,min,paged,restored});document.documentElement.appendChild(out);
`;
  fs.writeFileSync(file,'<!doctype html><html xmlns:epub="http://www.idpf.org/2007/ops"><head><meta charset="utf-8"><style>html,body{font:20px/1.5 serif}'+publisherCss+'</style><style>'+otherTheme+'</style></head><body '+bodyAttributes+'>'+markup+'<script>'+compat+'</script><script>'+script+'</script></body></html>');
  const args=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=390,800','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-'+name)];
  if(process.env.CHROME_TEST_NO_SANDBOX==='1') args.push('--no-sandbox');
  const r=spawnSync(binary,[...args,'file://'+file],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
  assert.equal(r.status,0,r.error?.message||r.stderr?.slice(-500));
  const m=r.stdout.match(/<pre id="result">([^<]+)<\/pre>/);assert.ok(m,'missing '+name+' result');
  const result=JSON.parse(m[1]);assert.ok(result.ok,name+': '+JSON.stringify(result));
  console.log('PASS '+name,JSON.stringify(result));
}
const guard='before.left===0&&after.left===28&&after.padRight===37&&after.top===before.top&&after.bottom===before.bottom&&after.nestedDelta===before.nestedDelta&&same(after,repeated)&&min.left===16&&same(before,paged)&&same(before,restored)&&after.scroll===390';
try {
  run('body-toc-specificity','class="toc"',list,css,guard);
  run('normal-linked-list','',list,css,'same(before,after)&&same(before,repeated)&&same(before,min)&&same(before,paged)&&same(before,restored)');
  run('cover-not-toc','epub:type="cover"',list,css,'same(before,after)&&same(before,min)&&same(before,paged)&&same(before,restored)');
  run('semantic-nav','', '<p>Unmodified ordinary prose.</p><nav epub:type="landmarks toc">'+list+'</nav>',css+'nav{padding:3px 0 5px!important}', 'before.bodyLeft===20&&after.bodyLeft===20&&after.left===28&&after.padLeft===8&&after.padRight===17&&after.top===before.top&&after.bottom===before.bottom&&after.nestedDelta===before.nestedDelta&&same(after,repeated)&&same(before,paged)&&same(before,restored)');
  run('semantic-nav-fixed-width','', '<p>Unmodified ordinary prose.</p><nav epub:type="toc">'+list+'</nav>',css+'nav{width:100%;padding:3px 0 5px!important;box-sizing:content-box}', 'before.bodyLeft===20&&after.bodyLeft===20&&after.left===28&&after.right===before.right&&after.padLeft===8&&after.padRight===17&&after.nestedDelta===before.nestedDelta&&same(after,repeated)&&same(before,paged)&&same(before,restored)');
  run('already-spaced-numbered-list','class="toc"',list,css+'ol.toc-list{list-style-type:decimal!important;padding:0 23px 0 56px!important}','before.left>=56&&same(before,after)&&same(before,repeated)&&same(before,min)&&same(before,paged)&&same(before,restored)');
  run('already-spaced-marker-visible','class="toc"',list,css+'ol.toc-list{list-style-type:decimal!important;padding:0 0 0 56px!important}','before.left>=56&&same(before,after)&&same(before,repeated)&&same(before,min)&&same(before,paged)&&same(before,restored)');
  run('inside-marker-unspaced','class="toc"',list,css+'ol.toc-list{list-style-type:decimal!important;list-style-position:inside!important}','after.padLeft===28&&after.padRight===37&&same(before,paged)&&same(before,restored)');
  run('semantic-role' ,'role="doc-toc"',list,css+'body[role="doc-toc"]{padding:40px 0 50px!important}',guard);
  run('inline-priority-restore','class="toc" style="padding:31px 4px 42px 5px!important"',list,css,'before.padLeft===5&&before.padRight===4&&after.padLeft===28&&after.padRight===37&&after.top===31&&after.bottom===42&&same(before,paged)&&same(before,restored)&&root.style.getPropertyPriority("padding-left")==="important"&&root.style.getPropertyPriority("padding-right")==="important"');
  run('rtl-physical-sides','class="toc" dir="rtl"',list,css,'after.padLeft===28&&after.padRight===37&&min.padLeft===16&&min.padRight===16&&same(before,paged)&&same(before,restored)');
  run('wider-publisher-padding' ,'class="toc"',list,css+'body.toc{padding:40px 50px 50px 45px!important}','same(before,after)&&same(before,repeated)&&same(before,min)&&same(before,paged)&&same(before,restored)');
  // The vertical renderer intentionally owns its own root padding and may change
  // other geometry; compare Flow gutter's inline declaration rather than whole geometry.
  run('vertical-toc','class="toc"',list,css+'body.toc{writing-mode:vertical-rl!important}','!root.style.getPropertyValue("padding-left")&&!root.style.getPropertyValue("padding-right")&&after.padLeft!==28&&after.padRight!==37');
  if(process.env.LEXI_TOC_EPUB){
    function extract(entry){const r=spawnSync('unzip',['-p',process.env.LEXI_TOC_EPUB,entry],{encoding:'utf8',maxBuffer:4*1024*1024});assert.equal(r.status,0);return r.stdout;}
    const actual=extract('OEBPS/inline_toc.xhtml');
    assert.match(actual,/<body class="toc">/);
    assert.match(actual,/<ol class="toc-list">/);
    const originalCss=extract('OEBPS/styles/stylesheet.css');
    // These extracted rules are declaration-only and no URLs/scripts are admitted.
    const extracted=Array.from(originalCss.matchAll(/^(?:body|body\.toc|ol\.toc-list)\s*\{[^{}\n]*\}/gm),m=>m[0]).join('\n');
    assert.match(extracted,/body\.toc\s*\{\s*padding:\s*2em 0 2\.5em 0 !important/);
    assert.match(extracted,/body\s*\{\s*margin:\s*0 5% !important/);
    assert.ok(!/url\s*\(|@import|<\/?script/i.test(extracted));
    run('uploaded-epub-rules','class="toc"',list,extracted,guard);
  }
  const stressEpub = process.env.LEXI_STRESS_EPUB || path.join(root, 'dev-epubs', 'LexiVoice-Reader-Compatibility-Stress.epub');
  if (fs.existsSync(stressEpub)) {
    function extractStress(entry){const r=spawnSync('unzip',['-p',stressEpub,entry],{encoding:'utf8',maxBuffer:4*1024*1024});assert.equal(r.status,0);return r.stdout;}
    const c03 = extractStress('OEBPS/Text/c03.xhtml');
    const c03Common = extractStress('OEBPS/Styles/common.css');
    const c03Numbers = extractStress('OEBPS/Styles/numbers.css');
    assert.ok(!/url\s*\(|@import|<\/?script/i.test(c03Common + c03Numbers));
    const bodyMatch = c03.match(/<body([^>]*)>([\s\S]*?)<\/body>/i);
    assert.ok(bodyMatch, 'missing c03 body');
    const c03File = path.join(tmp, 'c03-stress.html');
    const c03Script = `
const root=document.body, nav=document.querySelector('nav'), h1=document.querySelector('h1');
const links=Array.from(nav.querySelectorAll('a[href]'));
const paras=Array.from(document.querySelectorAll('p'));
const snapshot=()=>{
  const br=root.getBoundingClientRect(), bcs=getComputedStyle(root), nr=nav.getBoundingClientRect();
  const badLinks=links.filter(a=>{
    const r=a.getBoundingClientRect();
    return !(r.width>0&&r.height>0&&r.left>=28-0.5&&r.right<=390-37+0.5&&a.scrollWidth<=a.clientWidth+1);
  }).length;
  const badParas=paras.filter(p=>{const r=p.getBoundingClientRect();return r.left<28-0.5||r.right>390-37+0.5;}).length;
  return {
    linkCount:links.length,
    padLeft:parseFloat(bcs.paddingLeft),
    padRight:parseFloat(bcs.paddingRight),
    navLeft:nr.left,navRight:nr.right,
    h1Left:h1.getBoundingClientRect().left,
    badLinks,badParas,
    scroll:document.documentElement.scrollWidth,
    client:document.documentElement.clientWidth
  };
};
const before=snapshot();
LexiCompat.apply(${cfg});
const after=snapshot();
LexiCompat.apply({flowTocMarginLeftPx:28,flowTocMarginRightPx:37,isPaged:true});
const paged=snapshot();
LexiCompat.apply(${cfg});
const backToFlow=snapshot();
const ok=after.linkCount===120&&after.padLeft===28&&after.padRight===37&&after.h1Left>=28&&after.navLeft>=28&&after.navRight<=390-37&&after.badLinks===0&&after.badParas===0&&after.scroll<=after.client&&paged.padLeft===before.padLeft&&paged.padRight===before.padRight&&JSON.stringify(after)===JSON.stringify(backToFlow);
const out=document.createElement('pre');out.id='result';out.textContent=JSON.stringify({ok,before,after,paged,backToFlow});document.documentElement.appendChild(out);
`;
    fs.writeFileSync(c03File,'<!doctype html><html><head><meta charset="utf-8"><style>'+c03Common+'\n'+c03Numbers+'</style><style>'+theme+'</style></head><body'+bodyMatch[1]+'>'+bodyMatch[2]+'<script>'+compat+'</script><script>'+c03Script+'</script></body></html>');
    const args=['--headless','--disable-gpu','--disable-background-networking','--disable-dev-shm-usage','--window-size=390,800','--virtual-time-budget=3000','--dump-dom','--user-data-dir='+path.join(tmp,'profile-c03')];
    if(process.env.CHROME_TEST_NO_SANDBOX==='1') args.push('--no-sandbox');
    const r=spawnSync(binary,[...args,'file://'+c03File],{encoding:'utf8',timeout:30000,maxBuffer:4*1024*1024});
    assert.equal(r.status,0,r.error?.message||r.stderr?.slice(-500));
    const m=r.stdout.match(/<pre id="result">([^<]+)<\/pre>/);assert.ok(m,'missing c03 result');
    const result=JSON.parse(m[1]);assert.ok(result.ok,'c03-stress: '+JSON.stringify(result));
    console.log('PASS c03-stress',JSON.stringify(result));
  }
} finally {fs.rmSync(tmp,{recursive:true,force:true});}
