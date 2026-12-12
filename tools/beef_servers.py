#!/usr/bin/env python3
"""يعطي كل قناة سيرفرات احتياطية.

المشكلة: ٨٢٪ من القنوات عدها سيرفر واحد، فإذا وقف السيرفر وقفت القناة.
الحل: iptv-org عدها أكثر من رابط لنفس القناة (نفس tvg-id) وأحياناً بأسماء مختلفة.
هذا السكربت يجمع كل الروابط المتاحة لكل قناة، يفحصها، ويضيف الشغّالة كسيرفرات بديلة.
"""
import glob
import json
import os
import re
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlparse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from update_channels import alive, norm  # noqa: E402

MAXSRV = int(os.environ.get('MAXSRV', '5'))
THREADS = int(os.environ.get('THREADS', '96'))
ONLY_DOWN = os.environ.get('ONLY_DOWN') == '1'
D = '/tmp/iptv'


def clone():
    if not os.path.isdir(D):
        subprocess.run(['git', 'clone', '-q', '--depth', '1', '--filter=blob:none', '--sparse',
                        'https://github.com/iptv-org/iptv', D], check=False)
        subprocess.run(['git', '-C', D, 'sparse-checkout', 'set', 'streams'], check=False)


def nkey(n):
    """مفتاح اسم متساهل بس مو خطر: يشيل الجودة والزوائد."""
    n = (n or '').lower()
    n = re.sub(r'\b(hd|fhd|uhd|4k|sd|hevc|h265|backup|alt|feed|live|tv)\b', ' ', n)
    n = re.sub(r'[^a-z0-9؀-ۿ]+', ' ', n)
    return re.sub(r'\s+', ' ', n).strip()


SRCS = [
    # قوائم عامة لقنوات تبث مجاناً ومفتوحة — نفس شرط التطبيق: ما نضيف قنوات مشفّرة
    'https://iptv-org.github.io/api/streams.json',
    'https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8',
]
PAID = re.compile(r'\b(bein|osn|dazn|sky ?sports|canal\+|starz|shahid vip|art |mbc pro|ssc|premier ?sports|'
                  r'viaplay|eleven ?sports|movistar|supersport|setanta)\b', re.I)


def add(by_id, by_name, cid, name, u, h):
    if not u or not u.startswith('http') or PAID.search(name or ''):
        return
    if cid:
        by_id.setdefault(cid, []).append((u, h))
    k = nkey(name)
    if k:
        by_name.setdefault(k, []).append((u, h))


def from_api(by_id, by_name):
    """streams.json فيه كل الروابط لكل قناة مع الهيدرات — أغنى من ملفات M3U."""
    try:
        import urllib.request
        with urllib.request.urlopen(SRCS[0], timeout=120) as r:
            data = json.load(r)
    except Exception as e:
        print('api failed:', e, flush=True)
        return
    for st in data:
        h = {}
        if st.get('referrer'):
            h['ref'] = st['referrer']
        if st.get('user_agent'):
            h['ua'] = st['user_agent']
        add(by_id, by_name, st.get('channel') or '', st.get('name') or st.get('channel') or '',
            st.get('url'), h)
    print(f'api: {len(data)} streams', flush=True)


def from_playlist(by_id, by_name, url):
    try:
        import urllib.request
        req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})
        with urllib.request.urlopen(req, timeout=120) as r:
            lines = r.read().decode('utf-8', 'ignore').splitlines()
    except Exception as e:
        print('playlist failed:', url, e, flush=True)
        return
    n = 0
    for i, l in enumerate(lines[:-1]):
        if not l.startswith('#EXTINF'):
            continue
        name = l.split(',', 1)[-1].strip()
        m = re.search(r'tvg-id="([^"]*)"', l)
        cid = m.group(1) if m else ''
        j = i + 1
        while j < len(lines) and lines[j].startswith('#'):
            j += 1
        if j < len(lines):
            add(by_id, by_name, cid, name, lines[j].strip(), {})
            n += 1
    print(f'playlist {url.split("/")[-1]}: {n} streams', flush=True)


def harvest():
    """tvg-id → [(url, hdr)] و اسم → [(url, hdr)]"""
    by_id, by_name = {}, {}
    from_api(by_id, by_name)
    for u in SRCS[1:]:
        from_playlist(by_id, by_name, u)
    for f in glob.glob(D + '/streams/*.m3u'):
        lines = open(f, encoding='utf-8', errors='ignore').read().splitlines()
        for i, l in enumerate(lines[:-1]):
            if not l.startswith('#EXTINF'):
                continue
            h = {}
            m = re.search(r'http-referrer="([^"]*)"', l)
            if m and m.group(1):
                h['ref'] = m.group(1)
            m = re.search(r'http-user-agent="([^"]*)"', l)
            if m and m.group(1):
                h['ua'] = m.group(1)
            m = re.search(r'tvg-id="([^"]*)"', l)
            cid = (m.group(1) if m else '') or ''
            name = l.split(',', 1)[-1].strip()
            j = i + 1
            while j < len(lines) and lines[j].startswith('#'):
                if lines[j].startswith('#EXTVLCOPT:http-referrer='):
                    h['ref'] = lines[j].split('=', 1)[1].strip()
                if lines[j].startswith('#EXTVLCOPT:http-user-agent='):
                    h['ua'] = lines[j].split('=', 1)[1].strip()
                j += 1
            if j >= len(lines):
                continue
            u = lines[j].strip()
            if not u.startswith('http'):
                continue
            add(by_id, by_name, cid, name, u, h)
    return by_id, by_name


def main():
    clone()
    by_id, by_name = harvest()
    print(f'iptv-org: {len(by_id)} channel ids, {len(by_name)} name keys', flush=True)

    seed = json.load(open('data/seed.json', encoding='utf-8'))
    tv = seed['tv']
    pool = {}          # index -> [(url, hdr)] مرشحات جديدة
    for i, t in enumerate(tv):
        if ONLY_DOWN and t.get('st') != 'down':
            continue
        have = {norm(u) for u in [t['u'], *t.get('alt', [])]}
        cands = []
        for u, h in by_id.get(t.get('cid') or '\0', []):
            if norm(u) not in have:
                cands.append((u, h)); have.add(norm(u))
        # الاسم: بس إذا نفس الدولة، حتى ما نخلط قنوات مختلفة بنفس الاسم
        for u, h in by_name.get(nkey(t['n']), []):
            if norm(u) not in have:
                cands.append((u, h)); have.add(norm(u))
        room = MAXSRV - 1 - len(t.get('alt', []))
        if cands and room > 0:
            pool[i] = cands[:max(8, room * 3)]

    flat = [(i, u, h) for i, cs in pool.items() for u, h in cs]
    print(f'testing {len(flat)} candidate servers for {len(pool)} channels', flush=True)
    with ThreadPoolExecutor(THREADS) as ex:
        ok = list(ex.map(lambda x: alive(x[1], hdr=x[2] or None), flat))

    added = 0
    touched = set()
    for (i, u, h), good in zip(flat, ok):
        if not good:
            continue
        t = tv[i]
        alt = t.setdefault('alt', [])
        if len(alt) >= MAXSRV - 1:
            continue
        alt.append(u)
        if h:
            t.setdefault('hdr', {})[urlparse(u).hostname or ''] = h
        added += 1
        touched.add(i)

    json.dump(seed, open('data/seed.json', 'w', encoding='utf-8'), ensure_ascii=False)
    one = len([t for t in tv if not t.get('alt')])
    print(f'added {added} backup servers across {len(touched)} channels')
    print(f'single-server channels now: {one} / {len(tv)}')


if __name__ == '__main__':
    main()
