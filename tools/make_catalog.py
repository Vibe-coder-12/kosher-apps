#!/usr/bin/env python3
"""Makes app/src/main/assets/catalog.json, the list the store shows, from tools/apps.json.

    python3 -I tools/make_catalog.py <Android build-tools folder> [folder with ready downloads]

For every app with a file, the maker's newest APK is downloaded and read. It is taken only if it has the
package name and the signing certificate written in apps.json; otherwise the old entry stays and the
problem is printed. An app without "cert" is not added: its details are printed, to be checked and
written in by hand. GH_TOKEN is used to ask GitHub for the newest release ("repo" + "file"; without the token, "url", the last one known).
"file2" and "url2": a second file of the same version, for phones with another kind of processor.
With Pillow installed, the icons are made smaller. With rsvg-convert, icons that are only a drawing are made into a picture (draw_icon.py).
With SCAN set (as on GitHub), every new file is looked at by scan.py first, and what was not scanned before is
downloaded for it. A harmful file does not come into the list; if it was in it already, the app is taken out and
written under "harmful", so that the store warns whoever has it. "--again": all are downloaded and scanned anew.
"""
import base64, datetime, hashlib, io, json, os, re, shutil, struct, subprocess, sys, tempfile, urllib.request, zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
try:
    from PIL import Image
except ImportError:
    Image = None

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import scan
from draw_icon import draw

SCAN, AGAIN = bool(os.environ.get('SCAN')), '--again' in sys.argv
OWN = '--own' in sys.argv        # only the store itself, right after a new version of it: quicker
OUT = HERE.parent / 'app/src/main/assets/catalog.json'
ICON = 96           # the smallest icon size wanted, in pixels
MOST_ICON = 30_000  # bytes
MOST_NEWS = 600     # letters
NEW_DAYS = 14       # how long an app stays in the store's New list


def fetch(url, to=None):
    req = urllib.request.Request(url, headers={'User-Agent': 'kosher-apps-catalog'})
    token = os.environ.get('GH_TOKEN')
    if token and url.startswith('https://api.github.com/'):
        req.add_header('Authorization', 'Bearer ' + token)
    with urllib.request.urlopen(req, timeout=60) as r:
        if to is None:
            return r.read()
        size = 0
        with open(to, 'wb') as f:
            while b := r.read(1 << 20):
                f.write(b)
                size += len(b)
        want = r.headers.get('Content-Length')
        if want and int(want) != size:
            raise IOError('download cut short')


RELEASE = re.compile(r'https://github\.com/([^/]+/[^/]+)/releases/(?:(latest)/download|download/([^/]+))/[^/]+')


def ask(path):
    return json.loads(fetch('https://api.github.com/repos/' + path))


def address(app):
    """The maker's newest release, the file in it, and the second file if there is one. Without a release: the
    address in apps.json."""
    plain = {'browser_download_url': app['url']}, app.get('url2') and {'browser_download_url': app['url2']}
    if not os.environ.get('GH_TOKEN'):
        return None, *plain
    if 'repo' not in app:
        m = RELEASE.fullmatch(app['url'])
        if not m:
            return None, *plain
        try:
            rel = ask(m[1] + ('/releases/latest' if m[2] else '/releases/tags/' + m[3]))
        except OSError:
            return None, *plain
        name = app['url'].rsplit('/', 1)[1]
        digest = next((a.get('digest') for a in rel['assets'] if a['name'] == name), None)
        return rel, {'browser_download_url': app['url'], 'digest': digest}, None
    for rel in ask(app['repo'] + '/releases?per_page=20'):
        if rel['draft'] or rel['prerelease'] and not app.get('prerelease'):
            continue
        for a in rel['assets']:
            if re.fullmatch(app['file'], a['name']):
                return rel, a, next((x for x in rel['assets'] if app.get('file2') and re.fullmatch(app['file2'], x['name'])), None)
    raise IOError('no release has such a file')


# Lines in a maker's release text that say nothing to someone who uses the app
NOT_NEWS = re.compile(r"""https?:|www\.|\||[0-9a-f]{32}|\b(apks?|aab|sdk|api|r8|gpl\w*|adb|ci|sha-?256|magisk|github|readme|windows|linux|macos)\b
    |@\w|\b(porn|sex|nud(e|ity)|dating|casino|gambl)\w*
    |\.(zip|png|xml|kt|java|json)\b|(?-i:\b[a-z]+[A-Z][a-z]+[A-Z])|\(introduced\ with
    |updated\ the\ release|לא\ השתנ|הגרסה\ הציבורית|גרסה\ ציבורית|^first\ release
    |changelog|new\ contributors|first\ contribution|co-authored|version\ ?code|built?\ (from|on)|automatic\ build|\bsign(ed|ing)\b|debug|download|install|commit
    |workflow|unreleased|nightly|pre-?release|robolectric|unit\ test|keystore|licen[cs]e|google\ play|bump|min\ ?sdk|automatically\ when|new\ in\ this|translations:|^merge\b|refactor|minif
    |הורד|מוריד|התקנ|מתקינ|מעדכנים|חתו[םמ]|בנייה|ווינדוס|גרסת\ ניסיון|רישיון|לבודקים|פותח\ על\ ידי|גרסת\ (תוכנה|ספרייה|קדם)|למי\ שיש|^גרסה\ [\d.]+\ של|בדיקות\ אוטומטיות
    |^[^.!,;]{0,40}\bv?\d+(\.\d+)+\S*$|^(what'?s|מה)\ (new|changed|חדש|תוקן|עודכן)|^(changes|features|fixes|improved|fixed|added|new)\W*$""", re.I | re.X)


def plain_text(s):
    """What a maker wrote about a version: whole sentences, without headings, links and other marks."""
    s = re.sub(r'```.*?```|<!--.*?-->', '', s.replace('\r', ''), flags=re.S)
    s = re.sub(r'!\[[^\]]*\]\([^)]*\)|<[^>]+>', '', s)
    s = re.sub(r'\[([^\]]*)\]\([^)]*\)', r'\1', s)
    whole, joins = [], False
    for x in s.split('\n'):     # a sentence may go on over several lines
        x = x.rstrip()
        starts = re.match(r'\s*([-+*•]|\d+[.)])\s+', x)
        heading = re.match(r'\s*(#|\*\*[^*]+\*\*:?$)', x) or x.endswith(':')
        if joins and x.strip() and not starts and not heading:
            whole[-1] += ' ' + x.strip()
        elif x.strip() and not heading:
            whole.append(x[starts.end():] if starts else x)
        joins = bool(x.strip()) and not heading
    lines = []
    for x in whole:
        x = re.sub(r'^(feat|fix|perf)(\([^)]*\))?!?:\s*', '', x.strip())
        x = re.sub(r'[*_`#]+|\(#\d+\)|\s+by @\S+.*', ' ', x).replace('→', '>').replace('←', '<')
        x = ''.join(c if ord(c) < 0x2190 or 0xFB1D <= ord(c) < 0xFB50 else ' ' for c in x)
        x = re.sub(r'\s+', ' ', re.sub(r'\s+([.,:;)])', r'\1', x)).strip(' -:>')
        if len(x.split()) > 2 and x not in lines and not NOT_NEWS.search(x) and not re.match(r'(chore|docs|ci|build|test|style)\b.*:', x):
            lines.append(x[0].upper() + x[1:])
    return lines


def news(rel, app):
    """The date of a release and what is new in it: a few short lines."""
    if not rel:
        return {}
    got, size = [], 0
    for x in plain_text(rel.get('body') or '') if re.search(r'\d', rel['tag_name']) else ():     # a tag without a number: not about a version
        x = x if len(x) <= 180 else x[:177].rsplit(' ', 1)[0] + '...'
        if size + len(x) > MOST_NEWS or len(got) == 6:
            break
        got.append(x)
        size += len(x)
    return {'released': (rel.get('published_at') or '')[:10]} | ({'news': got} if got else {})


def png_size(b):
    return struct.unpack('>I', b[16:20])[0] if b[:8] == b'\x89PNG\r\n\x1a\n' else 0


def icon(tools, apk, badging):
    """The app's own icon as a small picture; made from its drawing if it has only that. None if there is none, or it can't be drawn."""
    names = re.findall(r"application-icon-\d+:'([^']+)'", badging)
    with zipfile.ZipFile(apk) as z:
        have = set(z.namelist())
        if any(n.endswith('.xml') for n in names):
            # An icon in layers: the plain picture for older phones has the same resource name
            res = subprocess.run([tools + '/aapt2', 'dump', 'resources', apk], capture_output=True, text=True).stdout
            for block in re.split(r'\n\s+resource ', res):
                if any(n in block for n in names):
                    names += re.findall(r'\(file\) (\S+\.(?:png|webp))', block)
        good = []
        for n in names:
            if n in have and n.endswith(('.png', '.webp')):
                b = z.read(n)
                good.append((png_size(b) or len(b) / 60, b))    # webp: a guess by its length
    good = [g for g in good if len(g[1]) <= MOST_ICON]
    if not good:
        try:
            return base64.b64encode(draw(tools, apk)).decode()
        except Exception as e:      # an app without an icon is still an app
            print(f'{Path(apk).stem}: no icon: {e}', file=sys.stderr)
            return None
    big = [g for g in good if g[0] >= ICON]
    return base64.b64encode((min if big else max)(big or good, key=lambda g: g[0])[1]).decode()


def smaller(icon):
    """The same picture in 96 pixels, if that takes less room."""
    raw = base64.b64decode(icon)
    if not Image or len(raw) < 2500 or raw[8:12] == b'WEBP' and Image.open(io.BytesIO(raw)).width <= ICON:
        return icon
    picture = Image.open(io.BytesIO(raw)).convert('RGBA')
    picture.thumbnail((ICON, ICON), Image.LANCZOS)
    out = io.BytesIO()
    picture.save(out, 'WEBP', quality=85, method=6)
    return base64.b64encode(out.getvalue()).decode() if len(out.getvalue()) < len(raw) else icon


def own_icon(app, got):
    """tools/icons has icons made by hand; they come before the app's own."""
    drawn = HERE / 'icons' / (app['id'] + '.png')
    if drawn.exists():
        got['icon'] = base64.b64encode(drawn.read_bytes()).decode()
    if got.get('icon'):
        got['icon'] = smaller(got['icon'])


def certificates(printed):
    """The signing certificates in what apksigner printed: "Signer #1 certificate SHA-256 digest: ...", in newer
    versions with other words before "certificate"."""
    found = re.findall(r'^(?!Source Stamp).*\bcertificate SHA-256 digest: ([0-9a-f]{64})\b', printed, re.M)
    if not found:
        raise IOError('no certificate in: ' + printed[:300].replace('\n', ' / '))
    return list(dict.fromkeys(found))


DENSITIES = {'ldpi': 120, 'mdpi': 160, 'tvdpi': 213, 'hdpi': 240, 'xhdpi': 320, 'xxhdpi': 480, 'xxxhdpi': 640}
ABIS = {'armeabi': 'armeabi', 'armeabi_v7a': 'armeabi-v7a', 'arm64_v8a': 'arm64-v8a', 'x86': 'x86', 'x86_64': 'x86_64'}


def look_at(tools, file):
    """An APK, or a bundle: a ZIP file (also called XAPK, APKM or APKS) with the APK files that one app was split
    into. Of a bundle: what its base APK says, and which APK files there are (`parts`), for the phone to choose from."""
    if not zipfile.is_zipfile(file):
        raise IOError('not an APK or a bundle that can be read')
    with zipfile.ZipFile(file) as z, tempfile.TemporaryDirectory() as tmp:
        names = z.namelist()
        if 'AndroidManifest.xml' in names:
            return look(tools, file)
        if any(n.lower().endswith('.obb') for n in names):
            raise IOError('a bundle with extra data files (OBB), which a store may not put in their place')
        apks = [n for n in names if n.lower().endswith('.apk')]
        if any(n.startswith('splits/') for n in apks):      # made by bundletool: the others are for Android 4
            apks = [n for n in apks if n.startswith('splits/')]
        base, parts, abis, package = None, [], [], set()
        for i, n in enumerate(apks):
            one = f'{tmp}/{i}.apk'
            with z.open(n) as r, open(one, 'wb') as w:
                shutil.copyfileobj(r, w)
            c = subprocess.run([tools + '/apksigner', 'verify', '--print-certs', '--min-sdk-version', '24', one], capture_output=True, text=True)
            if c.returncode:
                raise IOError(f'not properly signed: {n}')
            first = subprocess.run([tools + '/aapt2', 'dump', 'badging', one], capture_output=True, text=True).stdout.split('\n')[0]
            split = re.search(r" split='([^']*)'", first)
            split = split[1] if split else ''
            package.add((re.search(r"name='([^']+)'", first)[1], re.search(r"versionCode='(\d*)'", first)[1], tuple(certificates(c.stdout))))
            kind = split.rsplit('config.', 1)[1] if 'config.' in split else ''
            part = {'file': n}
            if split:
                part['split'] = split
            elif base:
                raise IOError('a bundle with more than one app in it')
            else:
                base = one
            if kind in ABIS:
                part['abi'] = ABIS[kind]
                abis += [ABIS[kind]] if ABIS[kind] not in abis else []
            if kind in DENSITIES:
                part['dpi'] = DENSITIES[kind]
            parts.append(part)
        if not base or len(package) != 1 or len({p.get('split') for p in parts}) != len(parts):
            raise IOError('a bundle whose parts do not belong together')
        got = look(tools, base)
        data = Path(file).read_bytes()
        return dict(got, base=got['sha256'], sha256=hashlib.sha256(data).hexdigest(), size=len(data), abis=abis or got['abis'], parts=parts)


def look(tools, apk):
    b = subprocess.run([tools + '/aapt2', 'dump', 'badging', apk], capture_output=True, text=True).stdout
    c = subprocess.run([tools + '/apksigner', 'verify', '--print-certs', apk], capture_output=True, text=True)
    if c.returncode:
        raise IOError('not properly signed')

    def one(r, text=b, default=''):
        m = re.search(r, text)
        return m[1] if m else default
    data = Path(apk).read_bytes()
    abis = re.findall(r"'([^']+)'", one(r'\nnative-code: (.*)'))
    abis += [a for a in re.findall(r"'([^']+)'", one(r'\nalt-native-code: (.*)')) if a not in abis]
    return {
        'package': one(r"package: name='([^']+)'"), 'code': int(one(r"versionCode='(\d+)'", default='0')),
        'version': one(r"versionName='([^']*)'").lstrip('vV'), 'min': int(one(r"\n(?:minSdkVersion|sdkVersion):'(\d+)'", default='1')),
        'target': int(one(r"targetSdkVersion:'(\d+)'", default='1')), 'abis': abis, 'size': len(data),
        'sha256': hashlib.sha256(data).hexdigest(), 'certs': certificates(c.stdout),
        'sha1s': re.findall(r'\bcertificate SHA-1 digest: ([0-9a-f]{40})\b', c.stdout),
        'permissions': sorted({p.split('.')[-1] for p in re.findall(r"uses-permission(?:-sdk-23)?: name='(android\.permission\.[^']+)'", b)}),
        'features': sorted(set(re.findall(r"\n  uses-feature: name='(android\.hardware\.(?:microphone|camera|telephony|bluetooth|nfc))'", b))),
        'icon': icon(tools, apk, b),
    }


def safe(app, got, before, files):
    """Has the files scanned; writes down what was found out. Raises IOError if they may not come into the list, and
    Harmful if there is something harmful in them."""
    hosts, partly = [], False
    for file, x in files:
        harm, told, h, p = scan.look(file, x['package'], x['sha1s'])
        if harm:
            raise Harmful('HARMFUL: ' + ', '.join(harm))
        hosts += h
        partly |= p
        for k, v in told.items():
            got[k] = sorted({*got.get(k, ()), *v})
    if hosts and set(hosts) - set(app.get('allow', ())):
        raise IOError('HELD, has addresses of bad websites in it: ' + ' '.join(sorted(set(hosts))[:10]))
    if before and 'services' in before:
        more = scan.SERIOUS & {*got['permissions'], *got['services']} - {*before['permissions'], *before['services'], *app.get('allow', ())}
        if more:
            raise IOError('HELD, the newer version also wants: ' + ' '.join(sorted(more)))
    for k in ('ads', 'counts'):
        if not got[k]:
            del got[k]
    if partly:
        got['partly'] = True        # too large to be scanned to the end
    got['scanned'] = datetime.date.today().isoformat()


class Harmful(IOError):
    pass


BAD = []        # harmful, and in the list until now


def make(app, old, tools, ready):
    base = {k: app[k] for k in ('id', 'name', 'other', 'maker', 'section', 'kinds', 'about', 'more', 'credit', 'notes', 'keypad', 'phones', 'merged') if k in app}
    if app.get('play') and not app.get('direct'):
        return dict(base, play=True, package=app['package']), None
    before = old.get(app['id'])
    if before:      # what was found out about the file, without the words of apps.json, which may have been taken out
        before = {k: v for k, v in before.items() if k not in ('other', 'kinds', 'more', 'credit', 'notes', 'keypad', 'phones', 'released', 'news')}
    kept = before and dict(base, **{k: v for k, v in before.items() if k not in base},
                           **{k: old[app['id']][k] for k in ('released', 'news') if k in old[app['id']]})
    try:
        rel, file, second = address(app)
        base.update(news(rel, app))
        if app.get('direct'):       # from the maker's own website: looked at by hand, not again by every run
            base.update({k: app[k] for k in ('play', 'direct', 'site', 'released') if k in app})
            if before and (before.get('url'), before.get('cert')) == (app['url'], app['cert']) and not AGAIN and (not SCAN or 'scanned' in before):
                got = dict(before, **base)
                own_icon(app, got)
                return got, None
        url, digest = file['browser_download_url'], (file.get('digest') or '').removeprefix('sha256:')
        same = not second or 'second' in before and (second.get('digest') or '').removeprefix('sha256:') == before['second']['sha256'] if before else False
        if digest and same and not AGAIN and (not SCAN or 'scanned' in before) and (digest, app.get('cert')) == (before.get('sha256'), before.get('cert')):
            got = dict(before, **base, url=url)     # not changed: no need to download it again
            own_icon(app, got)
            if second:
                got['second'] = dict(before['second'], url=second['browser_download_url'])
            else:
                got.pop('second', None)
            return got, None
        with tempfile.TemporaryDirectory() as tmp:
            files = []

            def read(url, name):
                apk = f'{ready or tmp}/{name}.apk'
                if not ready:
                    fetch(url, apk)
                x = look_at(tools, apk)
                files.append((apk, x))
                return x
            got = read(url, app['id'])
            two = second and read(second['browser_download_url'], app['id'] + '-2')
            if not app.get('cert'):
                return None, f"{app['id']}: new. package {got['package']}, cert {' '.join(got['certs'])}, wants {got['permissions']}"
            for x in (got, two):
                if x and (x['package'] != app['package'] or app['cert'] not in x['certs']):
                    return kept, f"{app['id']}: REFUSED, package {x['package']} cert {' '.join(x['certs'])} is not the one expected"
            if SCAN:
                safe(app, got, before, files)
    except Harmful as e:
        if kept and kept.get('sha256') != got['sha256']:
            return kept, f"{app['id']}: {e} (the version before it stays)"
        BAD.append({k: got[k] for k in ('package', 'code', 'version')} | {'name': app['name']})
        return None, f"{app['id']}: {e}"
    except Exception as e:
        return kept, f"{app['id']}: {e}"
    del got['certs'], got['sha1s']
    got['cert'] = app['cert']
    own_icon(app, got)
    if two:
        got['second'] = dict({k: two[k] for k in ('code', 'version', 'min', 'target', 'abis', 'size', 'sha256', 'base', 'parts') if k in two}, url=second['browser_download_url'])
    return dict(base, url=url, **{k: v for k, v in got.items() if v is not None}), None


def main():
    tools, ready = sys.argv[1], next((x for x in sys.argv[2:] if x[0] != '-'), None)
    apps = json.loads((HERE / 'apps.json').read_text('utf-8'))
    saved = json.loads(OUT.read_text('utf-8')) if OUT.exists() else {}
    old = {a['id']: a for a in saved.get('apps', [])}
    with ThreadPoolExecutor(3) as pool:
        made = list(pool.map(lambda a: (old[a['id']], None) if OWN and a['id'] in old and a['id'] != 'kosher-apps' else make(a, old, tools, ready), apps['apps']))
    for _, problem in made:
        if problem:
            print(problem)
    if bare := [a['id'] for a, _ in made if a and 'sha256' in a and not a.get('icon')]:
        print('without an icon:', ', '.join(bare))
    long_ago = (datetime.date.today() - datetime.timedelta(NEW_DAYS)).isoformat()
    for a, _ in made:       # the day it came into the store; without it, it is not in the store's New list
        if a and a['id'] not in old:
            a['added'] = datetime.date.today().isoformat()
        elif a:
            a.pop('added', None)
            if old[a['id']].get('added', '') > long_ago:
                a['added'] = old[a['id']]['added']
    listed = {(a['package'], a.get('code')) for a, _ in made if a}
    bad = {(b['package'], b['code']): b for b in saved.get('harmful', []) + BAD if (b['package'], b['code']) not in listed}
    new = {'format': 1, 'sections': apps['sections'], 'groups': apps['groups'], 'apps': [a for a, _ in made if a]}
    if bad:
        new['harmful'] = list(bad.values())
    if {k: v for k, v in saved.items() if k != 'made'} == new:
        print('nothing new')
        return
    new['made'] = datetime.date.today().isoformat()
    OUT.write_text(json.dumps(new, ensure_ascii=False, indent=1) + '\n', 'utf-8')
    print(len(new['apps']), 'apps')


if __name__ == '__main__':
    main()
