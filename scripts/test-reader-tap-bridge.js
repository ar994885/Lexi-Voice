const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const s=fs.readFileSync('app/src/main/java/com/example/epub/EpubParser.kt','utf8');
const start=s.indexOf('window.lexiReaderTapZone = function');
const end=s.indexOf('var lexiSelTimer',start);
assert(start>=0&&end>start);
const src=s.slice(start,end);
function fixture(paged,custom=true,selected=''){
 const calls=[];let click;
 const window={__lexiCustomTapZones:custom,__lexiPagedMode:false,innerWidth:360,innerHeight:800,
  getSelection:()=>selected,LexiBridge:{onCenterTapped:()=>calls.push(['center']),onSentenceTapped:i=>calls.push(['sentence',i]),onInternalLinkClicked:href=>calls.push(['internal',href]),onExternalLinkClicked:href=>calls.push(['external',href])}};
 if(paged)window.LexiBridge.onPagedSurfaceTapped=()=>calls.push(['paged']);
 else window.LexiBridge.onReaderTapZone=i=>calls.push(['flow',i]);
 window.lexiScrollToAnchor=id=>calls.push(['anchor',id]);
 vm.runInNewContext(src,{window,document:{documentElement:{clientWidth:360,clientHeight:800},addEventListener:(name,fn)=>{if(name==='click')click=fn;}},isFinite,Math,parseInt,isNaN});
 function tap(x,y,href=null){click({clientX:x,clientY:y,target:{closest:sel=>sel==='a'&&href?{hasAttribute:k=>k==='href',getAttribute:k=>k==='href'?href:null,href}:null},preventDefault(){},stopPropagation(){}});}
 return {calls,tap};
}
let checks=0;
for(let row=0;row<3;row++)for(let col=0;col<3;col++){
 const f=fixture(false);f.tap((col+.5)*120,(row+.5)*800/3);assert.deepEqual(f.calls,[['flow',row*3+col]]);checks++;
}
for(const xy of [[0,0],[180,400],[359,799]]){
 const p=fixture(true);p.tap(...xy);assert.deepEqual(p.calls,[['paged']]);checks++;
}
for(const paged of [true,false]){
 let f=fixture(paged);f.tap(0,0,'#footnote');assert.deepEqual(f.calls,[['anchor','footnote']]);checks++;
 f=fixture(paged);f.tap(0,0,'https://example.org');assert.deepEqual(f.calls,[['external','https://example.org']]);checks++;
 f=fixture(paged);f.tap(0,0,'chapter2.xhtml');assert.deepEqual(f.calls,[['internal','chapter2.xhtml']]);checks++;
 f=fixture(paged,true,'selected');f.tap(0,0);assert.deepEqual(f.calls,[]);checks++;
 f=fixture(paged,false);f.tap(0,0);assert.deepEqual(f.calls,[['center']]);checks++;
}
console.log(checks+' DOM tap-bridge checks passed (Flow all 9, Paged no coordinates, links, selections, disabled zones)');
