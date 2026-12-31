#!/usr/bin/env python3
"""يحوّل مخرجات الدليل (XMLTV) إلى ملف مضغوط يقرأه التطبيق.

الصيغة: {"t0": دقائق UTC لبداية النافذة, "ch": {"معرّف القناة": [[بداية بالدقائق, الطول, "الاسم"], ...]}}
الأوقات بالدقائق من t0 حتى يصغر الملف — ساعة البث ما تحتاج ثواني.
"""
import datetime
import glob
import io
import json
import os
import re
import sys

WORK = sys.argv[1] if len(sys.argv) > 1 else 'epg-work'
OUTF = sys.argv[2] if len(sys.argv) > 2 else 'data/epg.json'
HOURS = int(os.environ.get('EPG_HOURS', '40'))
MAXP = int(os.environ.get('EPG_MAX_PER_CH', '60'))

PROG = re.compile(
    r'<programme\b([^>]*)>(.*?)</programme>', re.S)
TITLE = re.compile(r'<title[^>]*>(.*?)</title>', re.S)


def unesc(s):
    s = re.sub(r'<!\[CDATA\[(.*?)\]\]>', r'\1', s, flags=re.S)
    for a, b in (('&lt;', '<'), ('&gt;', '>'), ('&quot;', '"'),
                 ('&apos;', "'"), ('&amp;', '&')):
        s = s.replace(a, b)
    return re.sub(r'\s+', ' ', s).strip()


def ts(v):
    """20261226183000 +0300 -> دقائق UTC"""
    m = re.match(r'\s*(\d{14})\s*([+-]\d{4})?', v or '')
    if not m:
        return None
    try:
        d = datetime.datetime.strptime(m.group(1), '%Y%m%d%H%M%S')
    except ValueError:
        return None
    off = 0
    if m.group(2):
        sg = 1 if m.group(2)[0] == '+' else -1
        off = sg * (int(m.group(2)[1:3]) * 60 + int(m.group(2)[3:5]))
    return int(d.replace(tzinfo=datetime.timezone.utc).timestamp() // 60) - off


def main():
    idmap = json.load(io.open(os.path.join(WORK, 'idmap.json'), encoding='utf-8'))
    now = int(datetime.datetime.now(datetime.timezone.utc).timestamp() // 60)
    t0, t1 = now - 60, now + HOURS * 60
    ch = {}
    files = sorted(glob.glob(os.path.join(WORK, '*.xml')))
    for p in files:
        if p.endswith('.channels.xml'):
            continue
        t = io.open(p, encoding='utf-8', errors='ignore').read()
        for m in PROG.finditer(t):
            attrs, body = m.group(1), m.group(2)
            c = re.search(r'channel="([^"]*)"', attrs)
            s = re.search(r'start="([^"]*)"', attrs)
            e = re.search(r'stop="([^"]*)"', attrs)
            if not (c and s):
                continue
            ourid = idmap.get(c.group(1))
            if not ourid:
                continue
            a = ts(s.group(1))
            if a is None or a > t1:
                continue
            b = ts(e.group(1)) if e else None
            dur = max(1, min(600, (b - a))) if b and b > a else 30
            if a + dur < t0:
                continue
            ti = TITLE.search(body)
            name = unesc(ti.group(1))[:70] if ti else ''
            if not name:
                continue
            ch.setdefault(ourid, []).append([a - t0, dur, name])
    out = {}
    for k, v in ch.items():
        v.sort(key=lambda x: x[0])
        # نشيل المكرر المتلاصق
        d, last = [], None
        for p in v:
            if last and p[0] == last[0] and p[2] == last[2]:
                continue
            d.append(p)
            last = p
        out[k] = d[:MAXP]
    doc = {'t0': t0, 'h': HOURS, 'ch': out}
    os.makedirs(os.path.dirname(OUTF) or '.', exist_ok=True)
    io.open(OUTF, 'w', encoding='utf-8').write(
        json.dumps(doc, ensure_ascii=False, separators=(',', ':')))
    n = sum(len(v) for v in out.values())
    print(f'الدليل: {len(out)} قناة · {n} برنامج · {os.path.getsize(OUTF)//1024} كيلوبايت')
    if not out:
        print('تحذير: ماكو أي برنامج — المصادر ما رجّعت شي')


if __name__ == '__main__':
    main()
