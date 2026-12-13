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

fs.writeFileSync(out, html);
console.log(`asset written: ${out} (${html.length} bytes, ${n} scripts, ${changed} lowered to ${target})`);
