#!/usr/bin/env python3
"""Finds apps that are new on GitHub and could be added: python3 -I tools/find.py <folder>

Searches GitHub for repositories that were worked on lately and speak of zmanim, siddurim, kosher phones and the
like (WORDS), for those whose maker gave them the topic "kosher-apps", and for everything by the makers who are
already in the list. Those with an APK on their release page are written to new.txt in the folder, each only once:
seen.txt there has the ones of earlier days. Nothing is added to the store by itself: a person looks at each app.
"""
import datetime, json, os, re, sys, time, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from make_catalog import fetch      # noqa: E402

DAYS = 21       # how far back; long enough for a repository that got its first APK some time after it was begun
PLAIN = '''zmanim siddur sidur tehillim tehilim halacha halachic mishnah mishna mishnayos mishnayot gemara talmud daf-yomi
    parsha chumash torah shabbos shabbat yahrzeit minyan minyanim luach "hebrew calendar" "jewish calendar" yiddish heimish
    frum chabad sefaria hebcal kosherjava kashrus kashrut "kosher phone" "kosher android" jtech jtechforums mitmachim netfree
    זמנים סידור תהילים תהלים הלכה משנה גמרא תורה שבת יארצייט מניין מנין "לוח שנה" שיעורים חרדי כשר נטפרי "מתמחים טופ" אידיש'''
WITH = 'jewish hebrew kosher shiurim shiur omer rabbi dumbphone "flip phone" keypad dpad'      # too wide without "android"

API = 'https://api.github.com/'
APK = re.compile(r'\.(apk|xapk|apkm|apks)$', re.I)       # an app, or a bundle of its parts

# What a page has to speak of to be worth a look; the searches also bring much that only has the same letters
FRUM = re.compile(r'''zmanim|siddur|tehill?im|mishna|halach|gemara|talmud|daf.yomi|shabb[aoe]|kosher|frum\b|heimish|yiddish|torah|jewish|judaism
    |hebrew.calendar|minyan|luach|kashr|jtech|mitmachim|netfree|shiurim|chabad|סידור|תהילים|תהלים|זמני|הלכ|משנה|גמרא|תורה|שבת|חרד|כשר|נטפרי|שיעורי.תורה|לוח.שנה
    |אידיש|מתמחים.טופ|מניין''', re.I | re.X)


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


def words(s):
    return [w for w in re.findall(r'"[^"]+"|\S+', s)]


def search(q):
    for turn in range(3):
        try:
            got = json.loads(fetch(API + 'search/repositories?' + urllib.parse.urlencode({'q': q, 'sort': 'updated', 'per_page': 100})))
            return [r['full_name'] for r in got['items']]
        except Exception as e:
            problem = e
            time.sleep(25)
    print('problem:', q, problem)
    return []


def main():
    folder = Path(sys.argv[1])
    seen_file, new_file = folder / 'seen.txt', folder / 'new.txt'
    seen = set(seen_file.read_text('utf-8').split()) if seen_file.exists() else set()
    apps = json.loads((HERE / 'apps.json').read_text('utf-8'))['apps']
    listed = {a.get('repo') or '/'.join(a['url'].split('/')[3:5]) for a in apps if not a.get('play')}
    since = (datetime.date.today() - datetime.timedelta(DAYS)).isoformat()
    asks = [f'{w} in:name,description,readme,topics pushed:>{since}' for w in words(PLAIN)]
    asks += [f'{w} android in:name,description,readme,topics pushed:>{since}' for w in words(WITH)]
    asks += [f'{w} apk in:name,description,readme pushed:>{since}' for w in words(PLAIN)]
    asks += ['topic:kosher-apps']
    owners = sorted({r.split('/')[0] for r in listed}, key=str.lower)
    asks += [' '.join('user:' + o for o in owners[i:i + 6]) + f' pushed:>{since}' for i in range(0, len(owners), 6)]
    found = set()
    for q in asks:
        found.update(search(q))
        time.sleep(2.1)     # GitHub allows 30 searches a minute
    known = {r.lower() for r in seen | listed}
    fresh = sorted(r for r in found if r.lower() not in known)
    print(len(found), 'repositories,', len(fresh), 'not looked at before', flush=True)
    with ThreadPoolExecutor(4) as pool:
        have = [x for some in pool.map(with_apk, [fresh[i:i + 40] for i in range(0, len(fresh), 40)]) for x in some]
    lines = []
    makers = {o.lower() for o in owners}
    for repo, text in have:
        if repo.split('/')[0].lower() in makers or len(set(w.lower() for w in FRUM.findall(text))) > 1 or FRUM.search(text.split('\n')[0]):
            lines.append(text)
        seen.add(repo)      # one without an APK is looked at again: it may get one
    if have:
        old = new_file.read_text('utf-8') if new_file.exists() else ''
        new_file.write_text(f'##### {datetime.date.today().isoformat()}: {len(lines)}\n' + '\n'.join(lines) + '\n' + old[:400_000], 'utf-8')
        seen_file.write_text('\n'.join(sorted(seen, key=str.lower)) + '\n', 'utf-8')
    print(len(lines), 'new with an APK')


if __name__ == '__main__':
    main()
