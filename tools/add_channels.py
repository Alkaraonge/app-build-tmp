"""إضافة قنوات مجانية جديدة من قوائم iptv-org العامة (قنوات مجانية متاحة للجميع فقط).
يفحص كل رابط، ويضيف الشغّال منها إلى data/seed.json بدون حذف أي قناة موجودة.
الاستخدام: python3 tools/add_channels.py 1000"""
import csv, glob, io, json, os, re, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlparse
sys.path.insert(0, os.path.dirname(__file__))
from update_channels import alive, key, norm  # noqa

WANT = int(sys.argv[1]) if len(sys.argv) > 1 else 1000
ARAB = {'IQ': 'IRAQ', 'SA': 'SAUDI', 'AE': 'UAE', 'KW': 'KUWAIT', 'QA': 'QATAR', 'BH': 'BAHRAIN', 'OM': 'OMAN', 'JO': 'JORDAN',
        'LB': 'LEBANON', 'SY': 'SYRIA', 'PS': 'PALESTINE', 'EG': 'EGYPT', 'YE': 'YEMEN', 'SD': 'SUDAN', 'LY': 'MAGHREB',
        'TN': 'MAGHREB', 'DZ': 'MAGHREB', 'MA': 'MAGHREB', 'MR': 'MAGHREB', 'TR': 'TURKEY', 'IR': 'IRAN'}
POP = ['TR', 'IR', 'US', 'UK', 'GB', 'FR', 'DE', 'IN', 'ES', 'IT', 'RU', 'PK', 'BR', 'MX', 'AR', 'CA', 'NL', 'BE', 'CH', 'AT',
       'GR', 'CY', 'AZ', 'JP', 'KR', 'CN', 'ID', 'MY', 'PH', 'TH', 'VN', 'NG', 'KE', 'ZA', 'PT', 'PL', 'RO', 'SE', 'NO', 'DK', 'FI']
BAD = re.compile(r'\b(xxx|adult|erotic|porn|sex|playboy|hustler|babes?)\b', re.I)
# قنوات مدفوعة/مشفّرة: ما نضيفها (مكانها VIP عبر مزوّد مرخّص)
PAID = re.compile(r'bein|d ?sports|directv|espn|sky ?(sport|cinema|max)|dazn|\bosn\b|tnt ?sports?|fox ?sports|movistar|eurosport|\bhbo\b|cinemax|showtime|starz|canal ?\+|setanta|supersport|\bssc\b|ad sports premium|star ?sports|sony ?(ten|six)|tod tv|shahid vip|mbc ?\+', re.I)
IPHOST = re.compile(r'^https?://\d{1,3}(\.\d{1,3}){3}')
# وضع الرياضة فقط: SPONLY=1 (وARABONLY=1 للعربية بس)
SPRX = re.compile(r'(?:^|[^a-z])(sports?|spor|deportes?|futbol|football|soccer|calcio|tennis|golf|nba|nfl|mlb|nhl|ufc|wwe'
                  r'|motogp|racing|cricket|rugby|boxing|arena|stadium|koora|kora|olympic|athletic|riyadiya|arryadia|al ?kass)'
                  r'|رياض|كورة|كوره|ملاعب|الدوري|مباريات|الكأس', re.I)
NOTSP = re.compile(r'radio|إذاعة|راديو|(?:^|[^a-z])fm(?:$|[^a-z])', re.I)
SPONLY = os.environ.get('SPONLY') == '1'
ARABONLY = os.environ.get('ARABONLY') == '1'


def is_sport(name, cats):
    if NOTSP.search(name):
        return False
    return 'sports' in (cats or '') or bool(SPRX.search(name))
CAP = {'TR': 120, 'IR': 80, 'US': 110, 'IN': 60, 'UK': 60, 'GB': 60, 'FR': 50, 'DE': 50, 'ES': 50, 'IT': 50, 'RU': 40, 'PK': 40, 'BR': 40, 'MX': 40}

def git(repo, sub, d):
    if not os.path.isdir(d):
        subprocess.run(['git', 'clone', '-q', '--depth', '1', '--filter=blob:none', '--sparse', f'https://github.com/iptv-org/{repo}', d], check=True)
        subprocess.run(['git', '-C', d, 'sparse-checkout', 'set', sub], check=True)

def rows(p):
    return list(csv.DictReader(open(p, encoding='utf-8')))

def main():
    git('iptv', 'streams', '/tmp/ac_iptv'); git('database', 'data', '/tmp/ac_db')
    db = '/tmp/ac_db/data/'
    chans = {r['id']: r for r in rows(db + 'channels.csv')}
    region = {}
    for r in rows(db + 'regions.csv'):
        for cc in re.split(r'[;,]', r.get('countries', '')):
            reg = {'EUR': 'EUROPE', 'AMER': 'AMERICAS', 'ASIA': 'ASIA', 'AFR': 'AFRICA', 'OCE': 'ASIA'}.get(r['code'])
            if reg: region.setdefault(cc.strip(), reg)
    logos = {}
    if os.path.exists(db + 'logos.csv'):
        for r in rows(db + 'logos.csv'):
            w = int(r.get('width') or 0)
            if r['channel'] not in logos or w > logos[r['channel']][0]:
                logos[r['channel']] = (w, r['url'])
    seed = json.load(open('data/seed.json', encoding='utf-8'))
    tv = seed['tv']
    have_u = {norm(u) for t in tv for u in [t['u'], *t.get('alt', [])]}
    have_c = {t.get('cid') for t in tv if t.get('cid')} | {key(t['n']) for t in tv}
    ids = {t['id'] for t in tv}
    cand = {}
    for f in glob.glob('/tmp/ac_iptv/streams/*.m3u'):
        L = open(f, encoding='utf-8', errors='ignore').read().splitlines()
        for i, l in enumerate(L[:-1]):
            if not l.startswith('#EXTINF'): continue
            name = l.split(',', 1)[-1].strip()
            if '[Geo-blocked]' in name or 'Not 24/7' in name: continue
            m = re.search(r'tvg-id="([^"@]*)', l); cid = m.group(1) if m else ''
            h = {}
            m = re.search(r'http-referrer="([^"]*)"', l); h.update({'ref': m.group(1)} if m else {})
            m = re.search(r'http-user-agent="([^"]*)"', l); h.update({'ua': m.group(1)} if m else {})
            j = i + 1
            while j < len(L) and L[j].startswith('#'):
                if L[j].startswith('#EXTVLCOPT:http-referrer='): h['ref'] = L[j].split('=', 1)[1].strip()
                if L[j].startswith('#EXTVLCOPT:http-user-agent='): h['ua'] = L[j].split('=', 1)[1].strip()
                j += 1
            if j >= len(L): continue
            u = L[j].strip()
            clean = re.sub(r'\s*\((\d+p|[^)]*)\)|\s*\[[^]]*\]', '', name).strip()
            c = chans.get(cid, {})
            if not u.startswith('http') or norm(u) in have_u: continue
            if c.get('is_nsfw') == 'TRUE' or c.get('closed') or BAD.search(clean) or PAID.search(clean) or IPHOST.match(u): continue
            k = cid or key(clean)
            if k in have_c or key(clean) in have_c: continue
            cc0 = (c.get('country') or (f.split('/')[-1][:2])).upper()
            if SPONLY and not is_sport(clean, c.get('categories', '')): continue
            if ARABONLY and cc0 not in ARAB: continue
            q = int((re.search(r'\((\d+)p\)', name) or [0, 0])[1])
            cand.setdefault(k, {'n': clean, 'cid': cid, 'cc': (c.get('country') or (f.split('/')[-1][:2])).upper(),
                                'cats': c.get('categories', ''), 'streams': []})['streams'].append((q, u, h))
    print('candidates', len(cand))

    def score(k):
        c = cand[k]; cc = c['cc']
        s = 0 if cc in ARAB else 1 + (POP.index(cc) if cc in POP else 60)
        if SPONLY: return s  # بوضع الرياضة ما نحتاج أفضلية إضافية
        if re.search(r'kids|animation|sports|news|movies|series|music|documentary', c['cats']): s -= 0.5
        return s
    order0 = sorted(cand, key=score); per = {}; order = []
    for k in order0:
        cc = cand[k]['cc']; lim = 9999 if SPONLY or (cc in ARAB and cc not in ('TR', 'IR')) else int(CAP.get(cc, 35) * float(os.environ.get('CAPX', '1')))
        if per.get(cc, 0) >= int(lim * 1.6): continue
        per[cc] = per.get(cc, 0) + 1; order.append(k)
    order = order[:int(WANT * 2.6)]
    taken = {}

    def check(k):
        c = cand[k]
        good = []
        for q, u, h in sorted(c['streams'], key=lambda x: -x[0])[:2]:
            if os.environ.get('DRY') or alive(u, hdr=h or None): good.append((u, h))
        return k, good
    added = []
    with ThreadPoolExecutor(int(os.environ.get('THREADS', '64'))) as ex:
        for k, good in ex.map(check, order):
            if len(added) >= WANT: break
            if not good: continue
            c = cand[k]; cats = c['cats']; cc = c['cc']
            lim = 9999 if SPONLY or (cc in ARAB and cc not in ('TR', 'IR')) else int(CAP.get(cc, 35) * float(os.environ.get('CAPX', '1')))
            if taken.get(cc, 0) >= lim: continue
            taken[cc] = taken.get(cc, 0) + 1
            if cc in ARAB: cat = ARAB[cc]
            elif 'kids' in cats or 'animation' in cats: cat = 'KIDS'
            elif 'sports' in cats: cat = 'SPORTS'
            elif 'news' in cats: cat = 'WNEWS'
            elif 'religious' in cats: cat = 'RELIGIOUS'
            elif re.search(r'movies|series|entertainment|music|documentary', cats) and cc not in region: cat = 'VARIETY'
            else: cat = region.get(cc, 'VARIETY')
            base = re.sub(r'[^a-z0-9]+', '-', c['n'].lower()).strip('-') or 'ch'
            i, nid = 2, base
            while nid in ids: nid = f'{base}-{i}'; i += 1
            ids.add(nid)
            t = {'cat': cat, 'id': nid, 'n': c['n'], 'u': good[0][0], 'logo': logos.get(c['cid'], (0, None))[1],
                 'ar': None, 'cid': c['cid'] or None, 'cc': 'UK' if cc == 'GB' else cc}
            if len(good) > 1: t['alt'] = [u for u, h in good[1:]]
            for u, h in good:
                if h: t.setdefault('hdr', {})[urlparse(u).hostname or ''] = h
            added.append(t)
    tv.extend(added)
    json.dump(seed, open('data/seed.json', 'w', encoding='utf-8'), ensure_ascii=False, indent=0)
    from collections import Counter
    print('added', len(added), Counter(t['cat'] for t in added).most_common())

if __name__ == '__main__':
    main()
