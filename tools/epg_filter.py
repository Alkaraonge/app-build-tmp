#!/usr/bin/env python3
"""يبني ملف قنوات مصغّر لكل مصدر دليل، فيه قنوات تطبيقنا فقط.
بدون هذا الترشيح راح يسحب آلاف القنوات الي ما تهمنا ويطول ساعات."""
import collections
import io
import json
import os
import re
import sys

EPG = sys.argv[1] if len(sys.argv) > 1 else 'epg-src'
OUT = sys.argv[2] if len(sys.argv) > 2 else 'epg-work'
SITES = (sys.argv[3].split(',') if len(sys.argv) > 3 else
         ['sat.tv', 'i.mjh.nz', 'shahid.mbc.net', 'elcinema.com', 'epg.iptvx.one'])

ARCC = {'IQ', 'EG', 'SA', 'AE', 'KW', 'QA', 'JO', 'LB', 'SY', 'MA',
        'DZ', 'TN', 'LY', 'OM', 'BH', 'YE', 'SD', 'PS'}
CATS = {'SPORTS', 'NEWS', 'KURDISTAN', 'VARIETY', 'KIDS', 'MOVIES'}


def base(x):
    return x.split('@')[0].lower()


def main():
    tv = json.load(io.open('data/channels.json', encoding='utf-8'))['tv']
    # القنوات الي نريد لها دليل: العربية وكل التصنيفات المهمة
    want = {}
    for c in tv:
        cid = c.get('cid')
        if not cid:
            continue
        if c.get('cc') in ARCC or c.get('cat') in CATS:
            want.setdefault(base(cid), c['id'])
    os.makedirs(OUT, exist_ok=True)
    idmap, made = {}, []
    for site in SITES:
        d = os.path.join(EPG, 'sites', site)
        if not os.path.isdir(d):
            print('ماكو مصدر:', site)
            continue
        rows, seen = [], set()
        for f in sorted(os.listdir(d)):
            if not f.endswith('.channels.xml'):
                continue
            t = io.open(os.path.join(d, f), encoding='utf-8', errors='ignore').read()
            for m in re.finditer(r'<channel\b[^>]*>.*?</channel>|<channel\b[^>]*/>', t, re.S):
                tag = m.group(0)
                x = re.search(r'xmltv_id="([^"]*)"', tag)
                if not x:
                    continue
                k = base(x.group(1))
                if k not in want or x.group(1) in seen:
                    continue
                seen.add(x.group(1))
                rows.append(tag)
                idmap[x.group(1)] = want[k]
        if not rows:
            continue
        p = os.path.join(OUT, site + '.channels.xml')
        io.open(p, 'w', encoding='utf-8').write(
            '<?xml version="1.0" encoding="UTF-8"?>\n<channels>\n' +
            '\n'.join(rows) + '\n</channels>\n')
        made.append((site, p, len(rows)))
        print(f'{site}: {len(rows)} قناة')
    io.open(os.path.join(OUT, 'idmap.json'), 'w', encoding='utf-8').write(
        json.dumps(idmap, ensure_ascii=False))
    io.open(os.path.join(OUT, 'sites.txt'), 'w', encoding='utf-8').write(
        '\n'.join(p for _, p, _ in made))
    print('المجموع:', sum(n for _, _, n in made), 'مدخل |', len(set(idmap.values())), 'قناة')


if __name__ == '__main__':
    main()
