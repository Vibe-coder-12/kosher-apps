#!/usr/bin/env python3
"""Finds apps that are new on GitHub and could be added: python3 -I tools/find.py <folder>

Searches GitHub for repositories that were worked on lately and speak of zmanim, siddurim, kosher phones and the
like (WORDS), for those whose maker gave them the topic "kosher-apps", and for everything by the makers who are
already in the list. Those with an APK on their release page are written to new.txt in the folder, each only once:
seen.txt there has the ones of earlier days. Nothing is added to the store by itself: a person looks at each app.
"""
import datetime, json, re, sys, time, urllib.parse
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from make_catalog import fetch      # noqa: E402
from look import API, with_apk      # noqa: E402

DAYS = 30       # how far back; long enough for a repository that got its first APK some time after it was begun
PLAIN = '''zmanim siddur sidur tehillim tehilim halacha halachic mishnah mishna mishnayos mishnayot gemara talmud daf-yomi
    parsha chumash torah shabbos shabbat yahrzeit minyan minyanim luach "hebrew calendar" "jewish calendar" yiddish heimish
    frum chabad sefaria hebcal kosherjava kashrus kashrut "kosher phone" "kosher android" jtech jtechforums mitmachim netfree
    זמנים סידור תהילים תהלים הלכה משנה גמרא תורה שבת יארצייט מניין מנין "לוח שנה" שיעורים חרדי כשר נטפרי "מתמחים טופ" אידיש'''
WITH = 'jewish hebrew kosher shiurim shiur omer rabbi dumbphone "flip phone" keypad dpad'      # too wide without "android"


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
    print(len(found), 'repositories,', len(fresh), 'not looked at before')
    have = with_apk(fresh)
    lines = []
    for repo, text in have:
        lines.append(text)
        seen.add(repo)      # one without an APK is looked at again: it may get one
    if lines:
        old = new_file.read_text('utf-8') if new_file.exists() else ''
        new_file.write_text(f'##### {datetime.date.today().isoformat()}: {len(lines)}\n' + '\n'.join(lines) + '\n' + old[:400_000], 'utf-8')
        seen_file.write_text('\n'.join(sorted(seen, key=str.lower)) + '\n', 'utf-8')
    print(len(lines), 'new with an APK')


if __name__ == '__main__':
    main()
