#!/usr/bin/env node
// Pure/stub-DOM regression coverage; does not establish actual WebView painting.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const asset = fs.readFileSync('app/src/main/assets/reader-surface-contrast.js','utf8');
let count=0;
function test(label,fn){ fn(); count++; console.log('ok  '+label); }
function colorText(c) { return 'rgb('+c.slice(0,3).join(', ')+')'; }
function element(tag, cs={}, children=[], classes=[]) {
  const attrs=new Map();
  if(classes.length) attrs.set('class', classes.join(' '));
  const styles=new Map();
  const priorities=new Map();
  const node={ tagName:tag, id:'', children, cs, attrs, styles, priorities,
    classList:{contains:x=>classes.includes(x)},
    getAttribute:k=>attrs.get(k)??null, setAttribute:(k,v)=>attrs.set(k,v),
    removeAttribute:k=>attrs.delete(k), hasAttribute:k=>attrs.has(k),
    style:{
      getPropertyValue:k=>styles.get(k)||'',
      getPropertyPriority:k=>priorities.get(k)||'',
      // Simulate CSSOM canonicalization of inline hex colors.
      setProperty:(k,v,p='')=>{ if(k==='color' && /^#[0-9a-f]{6}$/.test(v)) {
        v=colorText([parseInt(v.slice(1,3),16),parseInt(v.slice(3,5),16),parseInt(v.slice(5,7),16)]);
      } styles.set(k,v); priorities.set(k,p); },
      removeProperty:k=>{styles.delete(k);priorities.delete(k);}
    }
  };
  children.forEach(child=>child.parent=node);
  return node;
}
function context(root,cfg={enabled:true,background:'#f3e2c5',foreground:'#2d2017'}) {
  let reads=0;
  const custom={textContent:''};
  function getComputedStyle(n) {
    reads++;
    return {display:'block',visibility:'visible',backgroundColor:'transparent',backgroundImage:'none',
      color:n.style.getPropertyValue('color') || n.cs.color || '#2d2017', ...n.cs,
      ...(n.style.getPropertyValue('color')?{color:n.style.getPropertyValue('color')}:{} )};
  }
  const w={document:{body:root,getElementById:()=>custom},getComputedStyle,__lexiSurfaceContrastConfig:cfg};
  vm.runInNewContext(asset,{window:w});
  return { w, custom, reads:()=>reads };
}
function applyMath() { return context(element('BODY')).w.lexiSurfaceContrastMath; }

test('computed color parser covers RGB, HSL, alpha and hex',()=>{
  const m=applyMath();
  assert.deepEqual(Array.from(m.parseColor('hsl(0 0% 10%)')).map(Math.round),[26,26,26,1]);
  assert.deepEqual(Array.from(m.parseColor('rgb(255 20 0 / 50%)')),[255,20,0,.5]);
  assert.deepEqual(Array.from(m.parseColor('#10203080')).slice(0,3),[16,32,48]);
});
test('dark gradient uses a readable worst-stop foreground',()=>{
  const m=applyMath();
  const bg=m.paintedBackground({backgroundColor:'transparent',backgroundImage:'linear-gradient(135deg, rgb(16, 20, 35), rgb(45, 50, 63))'},[[243,226,197,1]]);
  assert.equal(bg.painted,true);
  const chosen=m.chooseForeground([45,32,23,1],bg.colors,[45,32,23,1]);
  assert.ok(m.minContrast(chosen,bg.colors)>=4.5);
  assert.deepEqual(Array.from(chosen),[255,255,255,1]);
});
test('warm theme fixes dark box headings and explicitly dark prose, not ordinary text',()=>{
  const h=element('H1',{color:'#111111'});
  const p=element('P',{color:'#111111'});
  const normal=element('P',{color:'#302010'});
  const already=element('H2',{color:'#ffffff'});
  const box=element('DIV',{color:'#111111',backgroundImage:'linear-gradient(45deg, #1c1a22, #282832)'},[h,p,already]);
  const root=element('BODY',{},[normal,box]);
  const {w}=context(root);
  assert.equal(box.styles.get('color'),'rgb(255, 255, 255)');
  assert.equal(h.styles.get('color'),'rgb(255, 255, 255)');
  assert.equal(p.styles.get('color'),'rgb(255, 255, 255)');
  assert.equal(normal.styles.size,0);
  assert.equal(already.styles.size,0);
  assert.equal(w.lexiApplySurfaceContrast(),3);
});
test('nested light surface cannot inherit unreadable white',()=>{
  const inner=element('DIV',{color:'#111111',backgroundColor:'#eeeeee'});
  const outer=element('DIV',{color:'#111111',backgroundColor:'#151515'},[inner]);
  context(element('BODY',{},[outer]));
  assert.equal(outer.styles.get('color'),'rgb(255, 255, 255)');
  assert.equal(inner.styles.get('color'),'rgb(17, 17, 17)');
});
test('unknown image-backed surfaces are not assigned guessed foregrounds',()=>{
  const box=element('DIV',{color:'#111111',backgroundColor:'#111111',backgroundImage:'url(cover.png)'});
  context(element('BODY',{},[box]));
  assert.equal(box.styles.size,0);
});
test('long prose sentence runs do not consume publisher container budget',()=>{
  const spans=Array.from({length:4200},()=>element('SPAN',{},[],['lexi-s']));
  const heading=element('H3',{color:'#151515'});
  const card=element('DIV',{backgroundImage:'linear-gradient(#171717, #353535)'},[heading]);
  const {reads}=context(element('BODY',{},[...spans,card]));
  assert.equal(heading.styles.get('color'),'rgb(255, 255, 255)');
  assert.ok(reads()<=3);
});
test('highlight and cloned surfaces are excluded; inline corrections yield to later highlights',()=>{
  const emphasis=element('EM',{color:'#101010'});
  const normalSentence=element('SPAN',{},[emphasis],['lexi-s']);
  const activeSentence=element('SPAN',{color:'#000000'},[],['lexi-s','lexi-active']);
  const highlight=element('SPAN',{color:'#000000'},[],['lexi-s','lexi-user-hl']);
  const clone=element('DIV',{color:'#000000',backgroundColor:'#111111'});
  clone.setAttribute('data-lexi-clone','front');
  const outer=element('DIV',{backgroundColor:'#111111'},[normalSentence,activeSentence,highlight,clone]);
  context(element('BODY',{},[outer]));
  assert.equal(emphasis.getAttribute('data-lexi-surface-fg'),'1');
  assert.equal(emphasis.styles.get('--lexi-local-foreground'),'#ffffff');
  assert.equal(emphasis.styles.get('color'),undefined);
  assert.equal(activeSentence.styles.size,0);
  assert.equal(highlight.styles.size,0);
  assert.equal(clone.styles.size,0);
});
test('repeat calls are cached and disabling compatibility restores original CSSOM values',()=>{
  const heading=element('H2',{color:'#151515'});
  heading.style.setProperty('color','#111111','important');
  heading.setAttribute('style','color:#111111 !important;');
  const box=element('DIV',{backgroundColor:'#111111'},[heading]);
  const {w,reads}=context(element('BODY',{},[box]));
  assert.equal(heading.styles.get('color'),'rgb(255, 255, 255)');
  const before=reads();
  w.lexiApplySurfaceContrast();
  assert.equal(reads(),before);
  w.__lexiSurfaceContrastConfig={enabled:false};
  w.lexiApplySurfaceContrast();
  assert.equal(heading.styles.get('color'),'rgb(17, 17, 17)');
  assert.equal(heading.style.getPropertyPriority('color'),'important');
  assert.equal(box.styles.size,0);
});
test('both hosts share the same script; custom/override styling controls it and highlights win',()=>{
  const flow=fs.readFileSync('app/src/main/java/com/example/ui/components/EpubWebView.kt','utf8');
  const paged=fs.readFileSync('app/src/main/java/com/example/ui/components/PagedReader.kt','utf8');
  assert.ok(flow.includes('reader-surface-contrast.js') && paged.includes('reader-surface-contrast.js'));
  assert.ok(flow.includes('put("enabled", usePublisher && !decor.overridePublisherColors)'));
  assert.ok(flow.includes('window.__lexiSurfaceContrastConfig = $contrastConfig'));
  assert.ok(flow.includes('if (window.lexiApplySurfaceContrast) window.lexiApplySurfaceContrast();'));
  assert.ok(flow.includes(':not(.lexi-active *):not(.lexi-user-hl *)'));
});
console.log(`${count} surface contrast checks passed (pure functions/stub DOM; WebView NOT RUN)`);
