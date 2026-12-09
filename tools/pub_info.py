"""يكتب data/latest.json أو data/beta.json بعد كل بناء — يُستدعى من build-a-radio.yml"""
import json, os, sys

kind = sys.argv[1] if len(sys.argv) > 1 else 'beta'
run = int(os.environ['RUN'])
repo = os.environ['REPO']
notes = os.environ.get('NOTES', '').split('\n')[0].replace('[نشر]', '').strip()[:200]
path = 'data/%s.json' % kind

old = {}
if os.path.exists(path):
    try:
        old = json.load(open(path))
    except Exception:
        old = {}
if int(old.get('build', 0)) > run:      # لا نرجع لنسخة أقدم
    sys.exit(0)

info = {
    'build': run,
    'version': '1.0.%d' % run,
    'url': 'https://github.com/%s/releases/download/a-radio-v1.0.%d/A-Radio-v1.0.%d.apk' % (repo, run, run),
    'notes': notes,
}
if kind == 'latest':
    info['rollout'] = int(os.environ.get('ROLLOUT', '100'))
    info['paused'] = False

json.dump(info, open(path, 'w'), ensure_ascii=False)
print('wrote', path, info['version'])
