#!/usr/bin/env python3
"""TV LIVE — تحديث القنوات تلقائياً (يشتغل على GitHub Actions كل 6 ساعات).

1. يقرأ data/seed.json (قائمة القنوات والإذاعات الأساسية).
2. يضيف الأسماء العربية من قاعدة iptv-org.
3. (اختياري --radio) إذاعات من Radio Browser — للتطبيق الثاني.
4. يفحص كل رابط وكل سيرفر بديل؛ الرابط اللي يفشل مرتين متتاليتين ينشال، والقناة تبقى ما دام عندها سيرفر شغّال.
5. يكتب data/channels.json اللي التطبيق يقرأه.
"""
import csv, io, json, re, sys, time, urllib.request, urllib.parse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone

OFFLINE = '--offline' in sys.argv
UA = 'Mozilla/5.0 (Linux; Android 12) TVLive/2.0'
ARABIC = re.compile('[؀-ۿ]')
RB_COUNTRIES = {'IQ': 'Iraq', 'SA': 'Saudi Arabia', 'AE': 'UAE', 'KW': 'Kuwait', 'QA': 'Qatar', 'BH': 'Bahrain',
                'OM': 'Oman', 'JO': 'Jordan', 'LB': 'Lebanon', 'SY': 'Syria', 'PS': 'Palestine', 'EG': 'Egypt',
                'YE': 'Yemen', 'MA': 'Morocco', 'DZ': 'Algeria', 'TN': 'Tunisia', 'LY': 'Libya', 'SD': 'Sudan'}
key = lambda s: re.sub(r'[^a-z0-9]', '', (s or '').lower())
norm = lambda u: re.sub(r'^https?://', '', (u or '').strip().rstrip('/'))


def get(url, n=None, timeout=12):
    req = urllib.request.Request(url, headers={'User-Agent': UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.headers.get('Content-Type', ''), r.read(n) if n else r.read()


def arabic_names():
    try:
        _, _, raw = get('https://raw.githubusercontent.com/iptv-org/database/master/data/channels.csv', timeout=60)
    except Exception as e:
        print('channels.csv:', e)
        return {}
    out = {}
    for r in csv.DictReader(io.StringIO(raw.decode('utf-8'))):
        alts = [a.strip() for a in (r.get('alt_names') or '').split(';')]
        ar = next((a for a in alts if ARABIC.search(a)), None)
        if ar:
            ar = re.sub(r'\s*(بث مباشر|مباشر|الفضائية)\s*$', '', re.sub(r'^قناة\s+', '', ar)).strip()
            if 2 <= len(ar) <= 28:
                out.setdefault(key(r['name']), ar)
    return out


def radio_browser(existing):
    seen = {norm(r['u']) for r in existing} | {key(r['n']) for r in existing}
    add = []
    urls = [(f'https://de1.api.radio-browser.info/json/stations/bycountrycodeexact/{cc}?hidebroken=true&order=votes&reverse=true&limit=40', name)
            for cc, name in RB_COUNTRIES.items()]
    urls.append(('https://de1.api.radio-browser.info/json/stations/bytagexact/quran?hidebroken=true&order=votes&reverse=true&limit=40', 'Quran'))
    for url, cname in urls:
        try:
            _, _, raw = get(url, timeout=30)
            for s in json.loads(raw):
                u = (s.get('url_resolved') or s.get('url') or '').strip()
                n = (s.get('name') or '').strip()
                if not u.startswith('http') or not n or norm(u) in seen or key(n) in seen:
                    continue
                seen.add(norm(u)); seen.add(key(n))
                add.append({'id': 'rb-' + s['stationuuid'][:12], 'n': n[:60], 'u': u, 'country': cname,
                            'lang': (s.get('language') or '').lower(), 'logo': s.get('favicon') or None, 'src': 'rb'})
        except Exception as e:
            print('radio-browser', cname, e)
        time.sleep(0.3)
    return add


def alive(u, radio=False):
    for attempt in range(2):
        try:
            code, ctype, body = get(u, n=4096, timeout=12)
            if code >= 400:
                continue
            if radio:
                return True
            text = body[:4096].decode('utf-8', 'ignore')
            if '#EXTM3U' in text or 'mpegurl' in ctype.lower() or 'video' in ctype.lower() or 'octet' in ctype.lower():
                return True
        except Exception:
            pass
        time.sleep(1)
    return False


def main():
    seed = json.load(open('data/seed.json', encoding='utf-8'))
    try:
        health = json.load(open('data/health.json', encoding='utf-8'))
    except Exception:
        health = {}
    tv, radio = seed['tv'], seed.get('radio', [])
    if not OFFLINE:
        names = arabic_names()
        for t in tv:
            t.setdefault('ar', names.get(key(t['n'])))
        if '--radio' in sys.argv:
            radio = radio + radio_browser(radio)
        items = [('tv', {'u': u}) for t in tv for u in [t['u'], *t.get('alt', [])]] + [('radio', r) for r in radio]
        with ThreadPoolExecutor(48) as ex:
            res = list(ex.map(lambda it: alive(it[1]['u'], it[0] == 'radio'), items))
        ok_ratio = sum(res) / max(1, len(res))
        print(f'alive {sum(res)}/{len(res)} ({ok_ratio:.0%})')
        for (kind, it), ok in zip(items, res):
            h = health.setdefault(norm(it['u']), 0)
            health[norm(it['u'])] = 0 if ok else h + 1
        if ok_ratio < 0.3:
            print('too many failures — network problem? keeping everything this run')
            health = {k: 0 for k in health}
    ok = lambda u: health.get(norm(u), 0) < 2
    keep = lambda x: ok(x['u'])
    live_tv = []
    for t in tv:
        servers = [u for u in [t['u'], *t.get('alt', [])] if ok(u)]
        if not servers:
            continue
        t = dict(t, u=servers[0])
        if len(servers) > 1:
            t['alt'] = servers[1:]
        else:
            t.pop('alt', None)
        live_tv.append(t)
    out = {'updated': datetime.now(timezone.utc).isoformat(timespec='seconds'),
           'tv': live_tv,
           'radio': [r for r in radio if keep(r)][:400]}
    if not radio:
        out.pop('radio')
    out['stats'] = {'tv': len(out['tv']), 'tv_total': len(tv)}
    json.dump(out, open('data/channels.json', 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    json.dump(health, open('data/health.json', 'w', encoding='utf-8'), separators=(',', ':'))
    print(out['stats'])


if __name__ == '__main__':
    main()
