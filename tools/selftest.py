#!/usr/bin/env python3
"""فحص شامل للتطبيق: كل التبويبات والمجموعات واللغات على كل مقاسات الأجهزة.

يفحص: أخطاء الجافاسكربت، نصوص ما مترجمة، تجاوز العرض، الشريط السفلي يغطي المحتوى،
صفحات فاضية، أزرار ما تشتغل، والمتصفحات القديمة (شاشات السيارات).

    python tools/selftest.py <ملف.html> [--data data/channels.json] [--json out.json]
"""
import argparse
import asyncio
import json
import re
import sys

AR = re.compile(r'[\u0600-\u06FF]')
# لغات تكتب بالحروف العربية أصلاً — ما نحسب نصوصها خطأ
ARABIC_SCRIPT = {'ar', 'fa', 'ur', 'ku'}

VIEWPORTS = [
    ('phone',    390, 844),
    ('phone-sm', 360, 640),
    ('tablet',   820, 1180),
    ('tablet-l', 1180, 820),
    ('car-wide', 1280, 690),
    ('car-short', 1280, 480),
    # شاشتا سيارتَي المستخدم الحقيقيتين — كل تعديل ينفحص عليهن
    ('car-di100', 600, 1280),
    ('car-k65',   853, 480),
    ('car-geely', 1280, 800),
    ('tv',       1920, 1080),
]

LANGS = ['ar', 'en', 'tr', 'ru', 'zh', 'es', 'fr', 'ja', 'ku', 'sw']

HOME = 'nav [data-go="tab:home"]'
TABS = [('home', HOME), ('live', 'nav [data-go="tab:live"]'),
        ('vip', 'nav [data-go="tab:vip"]'), ('settings', 'nav [data-go="tab:more"]')]
# أسماء اللغات تنكتب بخطها الأصلي عمداً — مو نص ما انترجم
LANGNAMES = {'العربية', 'کوردی', 'فارسی', 'اردو'}


def strip_modern_css(html):
    """يحاكي متصفح قديم: يشيل @container ويفعّل بدائل @supports not"""
    out, i = [], 0
    while True:
        j = html.find('@container', i)
        if j < 0:
            out.append(html[i:]); break
        out.append(html[i:j])
        k = html.find('{', j) + 1; d = 1
        while k < len(html) and d > 0:
            if html[k] == '{': d += 1
            elif html[k] == '}': d -= 1
            k += 1
        i = k
    h = ''.join(out)
    tag = '@supports not (container-type:inline-size){'
    i = h.find(tag)
    if i < 0:
        return h
    k = h.find('{', i) + 1; d = 1
    while k < len(h) and d > 0:
        if h[k] == '{': d += 1
        elif h[k] == '}': d -= 1
        k += 1
    return h[:i] + h[h.find('{', i) + 1:k - 1] + h[k:]


async def page_for(ctx, path, data, errs):
    pg = await ctx.new_page()
    pg.on('pageerror', lambda e: errs.append(('pageerror', str(e)[:160])))
    def _con(m):
        t = m.text
        if m.type != 'error':
            return
        if 'ERR_FAILED' in t or 'ERR_ABORTED' in t or 'Failed to load resource' in t:
            return          # قطعناها إحنا بالفحص
        errs.append(('console', t[:160]))
    pg.on('console', _con)
    await pg.route('**/ver.json*', lambda r: r.fulfill(status=200, content_type='application/json', body='{"sha":"selftest"}'))
    await pg.route('**/channels.json*', lambda r: r.fulfill(status=200, content_type='application/json', body=data))
    await pg.route('**/hls.min.js', lambda r: r.fulfill(
        status=200, content_type='application/javascript',
        body='window.Hls=function(){};Hls.isSupported=function(){return false};'))
    # نمنع أي اتصال خارجي حتى الفحص يكون ثابت
    await pg.route(re.compile(r'^https?://(?!.*(channels|ver)\.json)'), lambda r: r.abort())
    await pg.goto('file://' + path)
    await pg.wait_for_timeout(2600)
    try:
        await pg.click('#spl button', timeout=1800)
    except Exception:
        pass
    await pg.wait_for_timeout(1200)
    # نشغّل المسارات الاختيارية مثل ما يسويها المستخدم: ندوس قنوات فعلياً حتى
    # يمتلي "آخر ما شاهدت" (ما يظهر إلا بقناتين فأكثر)، وبعدها نرجع للرئيسية.
    # الوصول لمتغيرات التطبيق من برّا ما يشتغل، والضغط يغطي المسار كله.
    try:
        await pg.click('nav [data-go="tab:live"]', timeout=2500)
        await pg.wait_for_timeout(700)
        for i in range(4):
            els = await pg.query_selector_all('.list .ch[data-ch]')
            if len(els) > i:
                await els[i].click()
                await pg.wait_for_timeout(420)
        await pg.click('nav [data-go="tab:home"]', timeout=2500)
        await pg.wait_for_timeout(800)
    except Exception:
        pass
    return pg


LAYOUT_JS = """() => {
  const out = {overflow: [], hidden: 0, hiddenWho: [], empty: false};
  // تجاوز أفقي حقيقي: الصفحة نفسها تتمدد أعرض من الشاشة
  const de = document.documentElement, ap = document.getElementById('app');
  const ox = Math.max(de.scrollWidth - de.clientWidth, ap ? ap.scrollWidth - ap.clientWidth : 0);
  if (ox > 2) out.overflow.push('page overflows by ' + ox + 'px');
  const nav = document.querySelector('nav');
  if (nav) {
    const nb = nav.getBoundingClientRect();
    document.querySelectorAll('.list .ch, .htile').forEach(e => {
      const r = e.getBoundingClientRect();
      if (r.top < nb.bottom && r.bottom > nb.top && r.left < nb.right && r.right > nb.left) { out.hidden++; if (out.hiddenWho.length < 3) out.hiddenWho.push((e.className||'') + ' | ' + (e.innerText||'').slice(0,24).split(String.fromCharCode(10)).join(' ')); }
    });
  }
  const app = document.getElementById('app');
  out.empty = !app || app.innerText.trim().length < 20;
  return out;
}"""


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('html')
    ap.add_argument('--data', default='data/channels.json')
    ap.add_argument('--json', default='')
    ap.add_argument('--quick', action='store_true')
    a = ap.parse_args()

    from playwright.async_api import async_playwright
    import os
    a.html = os.path.abspath(a.html)
    data = open(a.data, encoding='utf-8').read()
    src = open(a.html, encoding='utf-8').read()
    old_path = '/tmp/_selftest_old.html'
    open(old_path, 'w', encoding='utf-8').write(strip_modern_css(src))

    findings = []
    def note(kind, where, detail):
        findings.append({'kind': kind, 'where': where, 'detail': detail})

    async with async_playwright() as p:
        b = await p.chromium.launch(args=['--no-sandbox'])

        # ١) كل المقاسات: الصفحات الرئيسية والتخطيط
        vps = VIEWPORTS[:3] if a.quick else VIEWPORTS
        for name, w, h in vps:
            for label, path in (('modern', a.html), ('old-browser', old_path)):
                if label == 'old-browser' and not (name.startswith('car-') or name == 'phone'):
                    continue
                ctx = await b.new_context(viewport={'width': w, 'height': h})
                errs = []
                pg = await page_for(ctx, path, data, errs)
                tag = f'{name}/{label}'
                for tab, sel in TABS:
                    try:
                        await pg.click(sel, timeout=2500)
                        await pg.wait_for_timeout(700)
                    except Exception as e:
                        note('nav-fail', f'{tag}:{tab}', str(e)[:90]); continue
                    # إعادة رسم متأخرة ترجّع موضع التمرير، فننزل للأسفل مرتين
                    # ونتأكد إننا فعلاً بالنهاية قبل ما نقيس، وإلا يطلع إنذار كاذب
                    SCROLL = ("()=>{const a=document.getElementById('app');"
                              "if(a)a.scrollTop=a.scrollHeight;"
                              "window.scrollTo(0,document.body.scrollHeight);"
                              "return a?Math.round(a.scrollHeight-a.clientHeight-a.scrollTop):0}")
                    await pg.evaluate(SCROLL)
                    await pg.wait_for_timeout(450)
                    left = await pg.evaluate(SCROLL)
                    if left > 2:
                        await pg.wait_for_timeout(350)
                        left = await pg.evaluate(SCROLL)
                    await pg.wait_for_timeout(250)
                    lay = await pg.evaluate(LAYOUT_JS)
                    if lay['empty']:
                        note('empty-page', f'{tag}:{tab}', 'app content under 20 chars')
                    if lay['hidden']:
                        note('under-nav', f'{tag}:{tab}', f"{lay['hidden']} items behind the nav bar — " + '; '.join(lay.get('hiddenWho') or []))
                    if lay['overflow']:
                        note('overflow-x', f'{tag}:{tab}', ', '.join(lay['overflow'][:3]))
                for k, m in errs:
                    note('js-' + k, tag, m)
                await ctx.close()

        # ١ب) ريموت التلفزيون: نسوق التطبيق بالأسهم بس، بدون أي لمسة
        ctx = await b.new_context(viewport={'width': 1920, 'height': 1080})
        errs = []
        pg = await page_for(ctx, a.html, data, errs)
        who = """() => {const a=document.activeElement;
            return (!a||a===document.body)?'':(a.tagName+'|'+((a.innerText||a.getAttribute('aria-label')||'').trim().split(String.fromCharCode(10))[0].slice(0,24)))}"""
        moved, last = 0, await pg.evaluate(who)
        for k in ('ArrowDown', 'ArrowDown', 'ArrowDown', 'ArrowRight', 'ArrowUp', 'ArrowLeft'):
            await pg.keyboard.press(k)
            await pg.wait_for_timeout(220)
            now = await pg.evaluate(who)
            if now and now != last:
                moved += 1
            last = now
        if moved < 3:
            note('tv-remote', 'tv/dpad', f'التركيز ما تحرك إلا {moved} مرات من 6 ضغطات')
        if not await pg.evaluate("()=>document.getElementById('rot').classList.contains('tv')"):
            note('tv-remote', 'tv/mode', 'وضع الريموت ما انفعّل')
        ring = await pg.evaluate("""()=>{const a=document.activeElement;if(!a||a===document.body)return '';
            const s=getComputedStyle(a);return (s.outlineStyle!=='none'&&parseFloat(s.outlineWidth)>1)||/rgb/.test(s.boxShadow)?'ok':''}""")
        if not ring:
            note('tv-remote', 'tv/focus-ring', 'العنصر المركّز بدون إطار واضح')
        # القناة التالية والسابقة
        try:
            await pg.click('nav [data-go="tab:live"]')
            await pg.wait_for_timeout(700)
            gs = await pg.evaluate("()=>[...document.querySelectorAll('.chips button[data-g]')].map(x=>x.dataset.g)")
            for g in gs:
                if g != 'fav':
                    await pg.click(f'.chips button[data-g="{g}"]')
                    await pg.wait_for_timeout(800)
                    break
            els = await pg.query_selector_all('.list .ch[data-ch]')
            if els:
                await els[0].click()
                await pg.wait_for_timeout(1200)
            seq = []
            for k in ('PageDown', 'PageDown', 'PageUp'):
                await pg.keyboard.press(k)
                await pg.wait_for_timeout(1100)
                seq.append(await pg.evaluate(
                    "()=>{const o=document.querySelector('.ch.on .n b')||document.querySelector('.tag.nm');return o?o.textContent.trim():''}"))
            if len(set(x for x in seq if x)) < 2:
                note('tv-remote', 'tv/channel-keys', 'زرّا القناة ما بدّلوا القناة: ' + str(seq))
        except Exception as e:
            note('tv-remote', 'tv/channel-keys', str(e)[:90])
        for k, m in errs:
            note('js-' + k, 'tv/remote', m)
        await ctx.close()

        # ٢) كل مجموعات القنوات على مقاس الموبايل
        ctx = await b.new_context(viewport={'width': 390, 'height': 844})
        errs = []
        pg = await page_for(ctx, a.html, data, errs)
        tiles = await pg.evaluate("()=>[...document.querySelectorAll('.htile')].map(e=>e.dataset.go)")
        for go in tiles:
            try:
                await pg.click(HOME, timeout=2500); await pg.wait_for_timeout(500)
                await pg.click(f'.htile[data-go="{go}"]', timeout=2500); await pg.wait_for_timeout(800)
            except Exception as e:
                note('tile-fail', go, str(e)[:90]); continue
            n = await pg.evaluate("()=>document.querySelectorAll('.list .ch, .vpk, #app [data-go^=\"g:\"], #app [data-ch]').length")
            if n == 0:
                note('empty-group', go, 'no items rendered')
        for k, m in errs:
            note('js-' + k, 'groups', m)
        await ctx.close()

        # ٣) الترجمة: ما يبقى نص عربي بلغة غير عربية
        if not a.quick:
            for lang in LANGS:
                if lang in ARABIC_SCRIPT:
                    continue
                ctx = await b.new_context(viewport={'width': 390, 'height': 844})
                errs = []
                pg = await page_for(ctx, a.html, data, errs)
                await pg.evaluate("l=>setLang(l)", lang); await pg.wait_for_timeout(700)
                for tab, sel in TABS:
                    try:
                        await pg.click(sel, timeout=2500); await pg.wait_for_timeout(650)
                    except Exception:
                        continue
                    left = await pg.evaluate("""()=>{const o=[];const w=document.createTreeWalker(
                      document.getElementById('rot'),NodeFilter.SHOW_TEXT);
                      while(w.nextNode()){const s=w.currentNode.nodeValue.trim();
                        if(s&&/[\\u0600-\\u06FF]/.test(s)&&s.length<200)o.push(s)}
                      return [...new Set(o)]}""")
                    left = [x for x in left if x not in LANGNAMES]
                    if left:
                        note('untranslated', f'{lang}:{tab}', ' | '.join(left[:4]))
                for k, m in errs:
                    note('js-' + k, 'lang:' + lang, m)
                await ctx.close()

        await b.close()

    by = {}
    for f in findings:
        by.setdefault(f['kind'], []).append(f)
    print('=' * 62)
    print(f'A-Live TV self test — {len(findings)} findings')
    print('=' * 62)
    for kind in sorted(by, key=lambda k: -len(by[k])):
        print(f'\n[{kind}] {len(by[kind])}')
        for f in by[kind][:8]:
            print(f'  {f["where"]}: {f["detail"]}')
        if len(by[kind]) > 8:
            print(f'  … and {len(by[kind]) - 8} more')
    if a.json:
        json.dump(findings, open(a.json, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    hard = [f for f in findings if f['kind'].startswith('js-') or f['kind'] in ('empty-page', 'nav-fail', 'empty-group')]
    print(f'\nblocking: {len(hard)} | cosmetic: {len(findings) - len(hard)}')
    sys.exit(1 if hard else 0)


if __name__ == '__main__':
    asyncio.run(main())
