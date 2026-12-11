#!/usr/bin/env python3
"""TV LIVE — تحديث القنوات تلقائياً (يشتغل على GitHub Actions كل 6 ساعات).

1. يقرأ data/seed.json (قائمة القنوات والإذاعات الأساسية).
2. يضيف الأسماء العربية من قاعدة iptv-org.
3. (اختياري --radio) إذاعات من Radio Browser — للتطبيق الثاني.
4. يفحص كل رابط وكل سيرفر بديل؛ الرابط اللي يفشل مرتين متتاليتين ينشال، والقناة تبقى ما دام عندها سيرفر شغّال.
5. يكتب data/channels.json اللي التطبيق يقرأه.
"""
import csv, glob, io, json, os, re, subprocess, sys, time, urllib.request, urllib.parse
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


def hdr_for(t, u):
    """ترويسات خاصة بسيرفر معيّن (Referer / User-Agent) حسب اسم المضيف."""
    from urllib.parse import urlparse
    return ((t or {}).get('hdr') or {}).get(urlparse(u).hostname or '', {})


def get(url, n=None, timeout=12, hdr=None):
    h = {'User-Agent': (hdr or {}).get('ua') or UA}
    if (hdr or {}).get('ref'):
        h['Referer'] = hdr['ref']
    req = urllib.request.Request(url, headers=h)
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


SB_URL = 'https://zvpsqtojebktrhrfsbgg.supabase.co'
SB_KEY = 'sb_publishable_fuKYMjMaAeTyc16FVsF2hQ_RXALq8Ik'  # مفتاح عام: يسمح بالإرسال والملخص فقط


def failing_reports():
    """ملخص التقارير من التطبيق: أي قناة وأي سيرفر فشل (أرقام فقط)."""
    try:
        req = urllib.request.Request(SB_URL + '/rest/v1/rpc/tvlive_failing', data=b'{"hours":24}',
                                     headers={'apikey': SB_KEY, 'Content-Type': 'application/json', 'User-Agent': UA})
        with urllib.request.urlopen(req, timeout=30) as r:
            return json.loads(r.read())
    except Exception as e:
        print('reports:', e)
        return []


def iptv_candidates():
    """أسماء القنوات → روابط بديلة من iptv-org (للإصلاح التلقائي)."""
    d = '/tmp/iptv'
    if not os.path.isdir(d):
        subprocess.run(['git', 'clone', '-q', '--depth', '1', '--filter=blob:none', '--sparse',
                        'https://github.com/iptv-org/iptv', d], check=False)
        subprocess.run(['git', '-C', d, 'sparse-checkout', 'set', 'streams'], check=False)
    out = {}
    for f in glob.glob(d + '/streams/*.m3u'):
        lines = open(f, encoding='utf-8', errors='ignore').read().splitlines()
        for i, l in enumerate(lines[:-1]):
            if not l.startswith('#EXTINF'):
                continue
            name = l.split(',', 1)[-1]
            h = {}
            m = re.search(r'http-referrer="([^"]*)"', l)
            if m: h['ref'] = m.group(1)
            m = re.search(r'http-user-agent="([^"]*)"', l)
            if m: h['ua'] = m.group(1)
            j = i + 1
            while j < len(lines) and lines[j].startswith('#'):
                if lines[j].startswith('#EXTVLCOPT:http-referrer='): h['ref'] = lines[j].split('=', 1)[1].strip()
                if lines[j].startswith('#EXTVLCOPT:http-user-agent='): h['ua'] = lines[j].split('=', 1)[1].strip()
                j += 1
            if j >= len(lines):
                continue
            u = lines[j].strip()
            if not u.startswith('http') or '[Geo-blocked]' in name:
                continue
            k = key(re.sub(r'\s*\((\d+p|\w+)\)|\s*\[[^]]*\]', '', name))
            out.setdefault(k, []).append((u, h))
    return out


LASTCODE = {}
# دول عربية تحجب البث خارج المنطقة: فشل 403/451 من سيرفر أمريكي ما يعني القناة ميتة
GEOCC = {'IQ', 'SA', 'AE', 'KW', 'QA', 'BH', 'OM', 'JO', 'LB', 'SY', 'PS', 'EG', 'YE', 'SD', 'LY', 'TN', 'DZ', 'MA', 'MR'}


def alive(u, radio=False, hdr=None):
    for attempt in range(2):
        try:
            code, ctype, body = get(u, n=4096, timeout=12, hdr=hdr)
            LASTCODE[norm(u)] = code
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
    reports = [] if OFFLINE else failing_reports()
    reported = {}
    for r in reports:
        if r.get('fails'):
            reported.setdefault(r['channel_id'], []).append(r)
    fixes = []
    if not OFFLINE:
        names = arabic_names()
        for t in tv:
            t.setdefault('ar', names.get(key(t['n'])))
        if '--radio' in sys.argv:
            radio = radio + radio_browser(radio)
        items = [('tv', {'u': u, 'h': hdr_for(t, u), 'cc': t.get('cc')}) for t in tv for u in [t['u'], *t.get('alt', [])]] + [('radio', r) for r in radio]
        with ThreadPoolExecutor(48) as ex:
            res = list(ex.map(lambda it: alive(it[1]['u'], it[0] == 'radio', it[1].get('h')), items))
        ok_ratio = sum(res) / max(1, len(res))
        print(f'alive {sum(res)}/{len(res)} ({ok_ratio:.0%})')
        geo_skipped = 0
        for (kind, it), ok in zip(items, res):
            h = health.setdefault(norm(it['u']), 0)
            if ok:
                health[norm(it['u'])] = 0
                continue
            # 403/451 على قناة عربية = غالباً حجب جغرافي على سيرفر الفحص، مو عطل
            if it.get('cc') in GEOCC and LASTCODE.get(norm(it['u'])) in (403, 451):
                geo_skipped += 1
                continue
            health[norm(it['u'])] = h + 1
        print(f'geo-blocked (not counted as dead): {geo_skipped}')
        if ok_ratio < 0.3:
            print('too many failures — network problem? keeping everything this run')
            health = {k: 0 for k in health}
        else:
            # الإصلاح التلقائي: قناة مُبلَّغ عنها أو كل سيرفراتها ميتة → دوّر روابط بديلة وجرّبها
            dead = lambda u: health.get(norm(u), 0) >= 1
            need = [t for t in tv if t['id'] in reported or all(dead(u) for u in [t['u'], *t.get('alt', [])])]
            if need:
                cand = iptv_candidates()
                for t in need:
                    known = {norm(u) for u in [t['u'], *t.get('alt', [])]}
                    new = [(u, h) for u, h in cand.get(key(t['n']), []) if norm(u) not in known][:4]
                    goodh = [(u, h) for u, h in new if alive(u, hdr=h)]
                    good = [u for u, h in goodh]
                    from urllib.parse import urlparse
                    for u, h in goodh:
                        if h:
                            t.setdefault('hdr', {})[urlparse(u).hostname or ''] = h
                    for u in good:
                        health[norm(u)] = 0
                    # السيرفر المُبلَّغ عنه والفاشل بالفحص الحالي ينشال فوراً
                    for u in [t['u'], *t.get('alt', [])]:
                        if t['id'] in reported and dead(u):
                            health[norm(u)] = max(health.get(norm(u), 0), 2)
                    if good:
                        t.setdefault('alt', []).extend(good)
                    fixes.append({'id': t['id'], 'name': t.get('ar') or t['n'], 'reported': t['id'] in reported,
                                  'added_servers': len(good)})
                json.dump(seed, open('data/seed.json', 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
    ok = lambda u: health.get(norm(u), 0) < 2
    keep = lambda x: ok(x['u'])
    live_tv = []
    for t in tv:
        servers = [u for u in [t['u'], *t.get('alt', [])] if ok(u)]
        if not servers:
            # لا نحذف أي قناة: الفحص من خارج العراق قد يفشل وهي شغالة عندكم.
            # نبقيها بكل سيرفراتها مع علامة «قد لا تعمل» وتنزل لآخر القسم.
            live_tv.append(dict(t, st='down'))
            continue
        t = dict(t, u=servers[0])
        t.pop('st', None)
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
    out['stats'] = {'tv': len(out['tv']), 'tv_total': len(tv), 'down': sum(1 for t in out['tv'] if t.get('st') == 'down')}
    json.dump(out, open('data/channels.json', 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    json.dump(health, open('data/health.json', 'w', encoding='utf-8'), separators=(',', ':'))
    byid = {t['id']: t for t in tv}
    summary = {'updated': out['updated'], 'reports_24h': [
        {'channel': r['channel_id'], 'name': (byid.get(r['channel_id']) or {}).get('ar') or (byid.get(r['channel_id']) or {}).get('n'),
         'server': r['server'], 'fails': r['fails'], 'reports': r['reports']} for r in reports],
        'auto_fixes': fixes, 'channels_live': len(out['tv'])}
    json.dump(summary, open('data/reports.json', 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print(out['stats'])


if __name__ == '__main__':
    main()
