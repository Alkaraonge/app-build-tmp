"""يكتب بيانات تحديث الواجهة الفوري (JSON) — يُستدعى من web-ota.yml"""
import json, os
e = os.environ
msg = e.get('MSG', '').split('\n')[0].replace('[نشر]', '').strip()[:160]
r, c, f = e['GITHUB_REPOSITORY'], e['C'], e['F']
print(json.dumps({
    'v': int(e['V']), 'sha': e['SHA'], 'min': int(e['MIN']), 'sig': e['SIG'],
    'label': '1.5.%s.%s' % (e['MIN'], e.get('N', '0')), 'n': int(e.get('N', '0') or 0), 'notes': msg,
    'urls': ['https://cdn.jsdelivr.net/gh/%s@%s/%s' % (r, c, f),
             'https://raw.githubusercontent.com/%s/%s/%s' % (r, c, f)]}, ensure_ascii=False))
