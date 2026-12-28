#!/usr/bin/env python3
"""Looks for apps that could be added: python3 -I tools/look.py <Android build-tools folder>

For every maker or repository in look.txt, prints the APK files of its newest release, and what is inside
the ones that aren't too big. Then the apps in F-Droid (all with a free licence) that have to do with
Yiddishkeit. Nothing is added by itself: apps.json is written by hand.

With REPOS set to a list of repositories, it only names the APK files on their release pages, with the
beginning of what the maker wrote about the app (and nothing about repositories without an APK).
"""
import json, os, re, sys, tempfile, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from make_catalog import fetch, look_at      # noqa: E402

API = 'https://api.github.com/'
APK = re.compile(r'\.(apk|xapk|apkm|apks)$', re.I)       # an app, or a bundle of its parts
MOST = 200_000_000      # bytes; bigger files are only named


def one(tools, repo):
    out = [f'== {repo}']
    try:
        rels = json.loads(fetch(f'{API}repos/{repo}/releases?per_page=10'))
        rel = next((r for r in rels if not r['draft'] and any(APK.search(a['name']) for a in r['assets'])), None)
        if not rel:
            return '\n'.join(out + ['no release with an APK'])
        out.append(f"{rel['tag_name']} {rel['published_at'][:10]}{' prerelease' if rel['prerelease'] else ''}")
        for a in [a for a in rel['assets'] if APK.search(a['name'])][:6]:
            out.append(f"{a['browser_download_url']} {a['size']}")
            if a['size'] > MOST:
                continue
            with tempfile.TemporaryDirectory() as tmp:
                fetch(a['browser_download_url'], tmp + '/a.apk')
                got = look_at(tools, tmp + '/a.apk')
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


def with_apk(repos):
    """Names the APK files in the newest releases of many repositories (nothing is downloaded): a list of the
    repository and the text about it, without those that have none."""
    all = []
    ask = """%s: repository(owner: "%s", name: "%s") { nameWithOwner description stargazerCount licenseInfo { spdxId }
      about: object(expression: "HEAD:README.md") { ... on Blob { text } }
      releases(first: 4, orderBy: {field: CREATED_AT, direction: DESC}) { nodes { tagName isDraft isPrerelease publishedAt
        releaseAssets(first: 30) { nodes { name size downloadUrl downloadCount } } } } }"""
    for i in range(0, len(repos), 40):
        parts = [ask % ('r%d' % n, *re.sub(r'[^\w./-]', '', r).split('/')) for n, r in enumerate(repos[i:i + 40])]
        req = urllib.request.Request(API + 'graphql', json.dumps({'query': '{' + ' '.join(parts) + '}'}).encode(),
                                     {'Authorization': 'Bearer ' + os.environ['GH_TOKEN'], 'User-Agent': 'kosher-apps-catalog'})
        try:
            with urllib.request.urlopen(req, timeout=90) as r:
                data = json.load(r).get('data') or {}
        except Exception as e:
            print('problem:', repos[i], e)
            continue
        for repo in filter(None, data.values()):
            for rel in repo['releases']['nodes']:
                files = [a for a in rel['releaseAssets']['nodes'] if APK.search(a['name'])]
                if files and not rel['isDraft']:
                    lines = [' '.join(['==', repo['nameWithOwner'], '|', str(repo['stargazerCount']), '|', str((repo['licenseInfo'] or {}).get('spdxId')), '|',
                                       (repo['description'] or '').replace('\n', ' ')[:200], '|', rel['tagName'], (rel['publishedAt'] or '')[:10],
                                       'prerelease' if rel['isPrerelease'] else ''])]
                    lines += [f"{a['downloadUrl']} {a['size']} {a['downloadCount']}" for a in files[:8]]
                    lines.append('   ' + re.sub(r'<[^>]+>|https?://\S+|\s+', ' ', (repo['about'] or {}).get('text') or '')[:1500])
                    all.append((repo['nameWithOwner'], '\n'.join(lines)))
                    break
    return all


def main():
    if os.environ.get('REPOS'):
        for _, text in with_apk([r for r in os.environ['REPOS'].split() if r.count('/') == 1]):
            print(text)
        return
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
