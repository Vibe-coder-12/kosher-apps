#!/usr/bin/env python3
"""Looks for apps that could be added: python3 -I tools/look.py <Android build-tools folder>

For every maker or repository in look.txt, prints the APK files of its newest release, and what is inside
the ones that aren't too big. Then the apps in F-Droid (all with a free licence) that have to do with
Yiddishkeit. Nothing is added by itself: apps.json is written by hand.
"""
import json, re, sys, tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from make_catalog import fetch, look      # noqa: E402

API = 'https://api.github.com/'
MOST = 200_000_000      # bytes; bigger files are only named


def one(tools, repo):
    out = [f'== {repo}']
    try:
        rels = json.loads(fetch(f'{API}repos/{repo}/releases?per_page=10'))
        rel = next((r for r in rels if not r['draft'] and any(a['name'].endswith('.apk') for a in r['assets'])), None)
        if not rel:
            return '\n'.join(out + ['no release with an APK'])
        out.append(f"{rel['tag_name']} {rel['published_at'][:10]}{' prerelease' if rel['prerelease'] else ''}")
        for a in [a for a in rel['assets'] if a['name'].endswith('.apk')][:6]:
            out.append(f"{a['browser_download_url']} {a['size']}")
            if a['size'] > MOST:
                continue
            with tempfile.TemporaryDirectory() as tmp:
                fetch(a['browser_download_url'], tmp + '/a.apk')
                got = look(tools, tmp + '/a.apk')
            got['icon'] = bool(got['icon'])
            out.append(json.dumps(got, ensure_ascii=False))
    except Exception as e:
        out.append(f'problem: {e}')
    return '\n'.join(out)


def free():
    words = re.compile(r'\b(jew|jewish|judaism|hebrew|yiddish|zmanim|siddur|torah|tehillim|talmud|halach\w*|shabb\w*|kosher|omer|luach|mishnah?)\b', re.I)
    for package, app in json.loads(fetch('https://f-droid.org/repo/index-v2.json'))['packages'].items():
        m = app['metadata']
        texts = [str(m.get(k, {}).get('en-US', '')) for k in ('name', 'summary', 'description')]
        if found := words.findall(' '.join(texts)):
            print('F-Droid:', package, '|', texts[0], '|', texts[1], '|', m.get('license'), '|', m.get('sourceCode'), '|',
                  ' '.join(sorted({f.lower() for f in found})))


def main():
    repos = []
    for name in (HERE / 'look.txt').read_text('utf-8').split():
        if '/' in name:
            repos.append(name)
        else:       # a maker: all that they have
            repos += [r['full_name'] for r in json.loads(fetch(f'{API}users/{name}/repos?per_page=100')) if not r['fork']]
    with ThreadPoolExecutor(4) as pool:
        for text in pool.map(lambda r: one(sys.argv[1], r), repos):
            print(text, flush=True)
    free()


if __name__ == '__main__':
    main()
