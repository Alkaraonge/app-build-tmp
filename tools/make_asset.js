#!/usr/bin/env node
/* يبني ملف الواجهة اللي ينحط داخل التطبيق:
   ١) يبدّل رابط hls من الإنترنت للملف المحلي
   ٢) ينزّل مستوى الجافاسكربت حتى تشتغل على شاشات السيارات والأجهزة القديمة
      (الكود الأصلي يحتاج ES2020 = كروم ٨٠، وشاشات السيارات أقدم من هيك فتطلع شاشة سودة)

   الاستعمال: node tools/make_asset.js <المصدر> <الهدف> [chrome61]
*/
const fs = require('fs');
const esbuild = require('esbuild');

const [src, out, targetArg] = process.argv.slice(2);
if (!src || !out) {
  console.error('usage: node tools/make_asset.js <src.html> <out.html> [target]');
  process.exit(1);
}
const target = targetArg || 'chrome61';

let html = fs.readFileSync(src, 'utf8');

// ١) hls محلي بدل الـ CDN
html = html.replace(
  '<script src="https://cdnjs.cloudflare.com/ajax/libs/hls.js/1.5.13/hls.min.js"></script>',
  '<script src="hls.min.js"></script>'
);

// ٢) تنزيل مستوى كل سكربت داخلي
let n = 0, changed = 0;
html = html.replace(/<script>([\s\S]*?)<\/script>/g, (m, code) => {
  n++;
  // بيانات القنوات JSON كبير — ما نلمسه
  if (/^\s*const DATA=/.test(code)) return m;
  try {
    const r = esbuild.transformSync(code, {
      target,
      minify: false,
      // بدون format: نخلي الكود بنفس النطاق العام حتى السكربتات تتشارك المتغيرات
    });
    const js = r.code;
    if (js !== code) changed++;
    return '<script>' + js + '</script>';
  } catch (e) {
    console.error('transform failed on script', n, e.message);
    process.exit(1);
  }
});


// ٣) ترقيعات ES5 لدوال ما موجودة بمتصفحات الشاشات القديمة (كروم ٦٦ بشاشة السيارة)
const POLY = `<script>
/* polyfills — ES5 only */
(function(){
var A=Array.prototype,S=String.prototype,O=Object;
if(!O.fromEntries)O.fromEntries=function(it){var o={},a=it&&it.length!=null?it:Array.from(it);
 for(var i=0;i<a.length;i++){o[a[i][0]]=a[i][1]}return o};
if(!O.hasOwn)O.hasOwn=function(o,k){return O.prototype.hasOwnProperty.call(o,k)};
if(!A.flat)A.flat=function(d){d=d===undefined?1:d;var r=[];
 for(var i=0;i<this.length;i++){var v=this[i];
  if(Array.isArray(v)&&d>0){r=r.concat(A.flat.call(v,d-1))}else{r.push(v)}}return r};
if(!A.flatMap)A.flatMap=function(f,t){return A.flat.call(this.map(f,t),1)};
if(!A.at)A.at=function(i){i=Math.trunc(i)||0;if(i<0)i+=this.length;return this[i]};
if(!S.at)S.at=function(i){i=Math.trunc(i)||0;if(i<0)i+=this.length;return this[i]};
if(!S.replaceAll)S.replaceAll=function(a,b){
 if(a instanceof RegExp)return this.replace(a,b);
 return this.split(a).join(b)};
if(!S.trimStart)S.trimStart=function(){return this.replace(/^[\\s\\uFEFF\\xA0]+/,'')};
if(!S.trimEnd)S.trimEnd=function(){return this.replace(/[\\s\\uFEFF\\xA0]+$/,'')};
if(typeof globalThis==='undefined'){try{window.globalThis=window}catch(e){}}
if(typeof queueMicrotask==='undefined'){window.queueMicrotask=function(f){
 Promise.resolve().then(f).catch(function(e){setTimeout(function(){throw e})})}}
if(Promise&&!Promise.allSettled)Promise.allSettled=function(ps){
 return Promise.all(Array.prototype.map.call(ps,function(p){
  return Promise.resolve(p).then(function(v){return{status:'fulfilled',value:v}},
   function(r){return{status:'rejected',reason:r}})}))};
if(window.Element&&!Element.prototype.replaceChildren)Element.prototype.replaceChildren=function(){
 while(this.firstChild)this.removeChild(this.firstChild);
 for(var i=0;i<arguments.length;i++)this.append?this.append(arguments[i]):this.appendChild(arguments[i])};
})();
<\/script>`;
html = html.replace('</title>', '</title>\n' + POLY);

// ٤) inset ما تشتغل قبل كروم ٨٧ — نكتب البدائل قبلها
html = html.replace(/inset:\s*([^;}!]+)(!important)?/g, (m, val, imp) => {
  const p = val.trim().split(/\s+/);
  if (p.length === 1) p.push(p[0], p[0], p[0]);
  else if (p.length === 2) p.push(p[0], p[1]);
  else if (p.length === 3) p.push(p[1]);
  const b = imp || '';
  return `top:${p[0]}${b};right:${p[1]}${b};bottom:${p[2]}${b};left:${p[3]}${b};${m}`;
});



// ٥) @container ما تشتغل قبل كروم ١٠٥ — نولّد نسخة @media بديلة للمتصفحات القديمة فقط
{
  const blocks = [];
  const re = /@container\s*(\([^)]*\))\s*\{/g;
  let m;
  while ((m = re.exec(html))) {
    // نلگه نهاية البلوك بعدّ الأقواس
    let i = re.lastIndex, depth = 1;
    while (i < html.length && depth > 0) {
      if (html[i] === '{') depth++;
      else if (html[i] === '}') depth--;
      i++;
    }
    blocks.push({ cond: m[1], body: html.slice(re.lastIndex, i - 1) });
  }
  if (blocks.length) {
    const fb = '\n@supports not (container-type:inline-size){\n' +
      blocks.map(b => `@media ${b.cond}{${b.body}}`).join('\n') +
      '\n}\n';
    const k = html.lastIndexOf('</style>');
    if (k > -1) html = html.slice(0, k) + fb + html.slice(k);
    console.log(`container fallback: ${blocks.length} blocks mirrored as @media`);
  }
}

fs.writeFileSync(out, html);
console.log(`asset written: ${out} (${html.length} bytes, ${n} scripts, ${changed} lowered to ${target})`);
