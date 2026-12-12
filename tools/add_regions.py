#!/usr/bin/env python3
"""يضيف الإقليم (المحافظة/الولاية) لكل قناة من قاعدة iptv-org.

القنوات المحلية مثل قنوات أربيل والبصرة وصقلية ولومبارديا عدها كود إقليم
بقاعدة iptv-org (ISO 3166-2). نجيبه ونخزنه حتى التطبيق يعرض أقاليم داخل كل دولة.
"""
import csv
import io
import json
import os
import sys
import urllib.request

BASE = 'https://raw.githubusercontent.com/iptv-org/database/master/data/'


def fetch(name):
    req = urllib.request.Request(BASE + name, headers={'User-Agent': 'Mozilla/5.0'})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read().decode('utf-8', 'ignore')


def main():
    # الإقليم صار بملف feeds.csv تحت broadcast_area: s/IQ-AR إقليم، ct/... مدينة
    feeds = list(csv.DictReader(io.StringIO(fetch('feeds.csv'))))
    subs = {r['code']: r['name'] for r in csv.DictReader(io.StringIO(fetch('subdivisions.csv')))}
    cities = {r['code']: (r['name'], r['subdivision']) for r in csv.DictReader(io.StringIO(fetch('cities.csv')))}
    print(f'iptv-org: {len(feeds)} feeds, {len(subs)} subdivisions, {len(cities)} cities', flush=True)

    # cid -> (code, name) — الإقليم أولاً، وإذا ماكو ناخذ إقليم المدينة
    reg = {}
    for f in feeds:
        cid = f.get('channel')
        if not cid or cid in reg:
            continue
        areas = (f.get('broadcast_area') or '').split(';')
        code = name = None
        for a in sorted(areas):
            if a.startswith('s/'):
                code = a[2:]; name = subs.get(code, code); break
        if not code:
            for a in sorted(areas):
                if a.startswith('ct/'):
                    ci = cities.get(a[3:])
                    if ci:
                        code = ci[1] or a[3:]
                        name = subs.get(ci[1]) or ci[0]
                        break
        if code and name:
            reg[cid] = (code, name)

    seed = json.load(open('data/seed.json', encoding='utf-8'))
    n = 0
    cleared = 0
    for t in seed['tv']:
        r = reg.get(t.get('cid') or '')
        if r:
            if t.get('sub') != r[0]:
                n += 1
            t['sub'], t['subn'] = r
        elif 'sub' in t:
            t.pop('sub', None); t.pop('subn', None); cleared += 1

    json.dump(seed, open('data/seed.json', 'w', encoding='utf-8'), ensure_ascii=False)
    have = [t for t in seed['tv'] if t.get('sub')]
    cc = {}
    for t in have:
        cc[t.get('cc')] = cc.get(t.get('cc'), 0) + 1
    top = sorted(cc.items(), key=lambda x: -x[1])[:12]
    print(f'tagged {n} channels with a region ({len(have)} total, {cleared} cleared)')
    print('top countries:', top)


if __name__ == '__main__':
    main()
