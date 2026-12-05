#!/bin/sh
# يكتب data/ver.json بالـ commit اللي بيه آخر channels.json — التطبيق ينزّل الملف الكبير من jsDelivr بهذي النسخة الثابتة
set -e
SHA=$(git log -1 --format=%H -- data/channels.json)
printf '{"sha":"%s","updated":"%s"}\n' "$SHA" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > data/ver.json
git add data/ver.json
git diff --cached --quiet && exit 0
git commit -qm "ver: $SHA"
for i in 1 2 3; do git pull -q --rebase -X theirs origin tv-live-vip && git push -q origin HEAD:tv-live-vip && break; sleep 5; done
curl -s "https://purge.jsdelivr.net/gh/$GITHUB_REPOSITORY@tv-live-vip/data/ver.json" >/dev/null || true
