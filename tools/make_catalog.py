#!/usr/bin/env python3
"""Makes app/src/main/assets/catalog.json, the list the store shows, from tools/apps.json.

    python3 -I tools/make_catalog.py <Android build-tools folder> [folder with ready downloads]

For every app with a file, the maker's newest APK is downloaded and read. It is taken only if it has the
package name and the signing certificate written in apps.json; otherwise the old entry stays and the
problem is printed. An app without "cert" is not added: its details are printed, to be checked and
written in by hand. GH_TOKEN is used to ask GitHub for the newest release ("repo" + "file"; without the token, "url", the last one known).
"""
import base64, datetime, hashlib, json, os, re, struct, subprocess, sys, tempfile, urllib.request, zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUT = HERE.parent / 'app/src/main/assets/catalog.json'
ICON = 96           # the smallest icon size wanted, in pixels
MOST_ICON = 30_000  # bytes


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


def address(app):
    """The address of the newest file, and its SHA-256 if GitHub gives it."""
    if 'repo' not in app or not os.environ.get('GH_TOKEN'):
        return app['url'], None
    for rel in json.loads(fetch(f"https://api.github.com/repos/{app['repo']}/releases?per_page=20")):
        if rel['draft'] or rel['prerelease'] and not app.get('prerelease'):
            continue
        for a in rel['assets']:
            if re.fullmatch(app['file'], a['name']):
                return a['browser_download_url'], (a.get('digest') or '').removeprefix('sha256:')
    raise IOError('no release has such a file')


def png_size(b):
    return struct.unpack('>I', b[16:20])[0] if b[:8] == b'\x89PNG\r\n\x1a\n' else 0


def icon(tools, apk, badging):
    """The app's own icon as a small picture, or None if it only has a drawing."""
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
        return None
    big = [g for g in good if g[0] >= ICON]
    return base64.b64encode((min if big else max)(big or good, key=lambda g: g[0])[1]).decode()


def certificates(printed):
    """The signing certificates in what apksigner printed: "Signer #1 certificate SHA-256 digest: ...", in newer
    versions with other words before "certificate"."""
    found = re.findall(r'^(?!Source Stamp).*\bcertificate SHA-256 digest: ([0-9a-f]{64})\b', printed, re.M)
    if not found:
        raise IOError('no certificate in: ' + printed[:300].replace('\n', ' / '))
    return list(dict.fromkeys(found))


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
        'permissions': sorted({p.split('.')[-1] for p in re.findall(r"uses-permission(?:-sdk-23)?: name='(android\.permission\.[^']+)'", b)}),
        'features': sorted(set(re.findall(r"\n  uses-feature: name='(android\.hardware\.(?:microphone|camera|telephony|bluetooth|nfc))'", b))),
        'icon': icon(tools, apk, b),
    }


def make(app, old, tools, ready):
    base = {k: app[k] for k in ('id', 'name', 'other', 'maker', 'section', 'about', 'notes', 'keypad') if k in app}
    if app.get('play'):
        return dict(base, play=True, package=app['package']), None
    before = old.get(app['id'])
    try:
        url, digest = address(app)
        if digest and before and (digest, app.get('cert')) == (before.get('sha256'), before.get('cert')):
            return dict(before, **base, url=url), None      # not changed: no need to download it again
        with tempfile.TemporaryDirectory() as tmp:
            apk = f"{ready}/{app['id']}.apk" if ready else f'{tmp}/app.apk'
            if not ready:
                fetch(url, apk)
            got = look(tools, apk)
        certs = got.pop('certs')
    except Exception as e:
        return before and dict(before, **base), f"{app['id']}: {e}"
    if not app.get('cert'):
        return None, f"{app['id']}: new. package {got['package']}, cert {' '.join(certs)}, wants {got['permissions']}"
    if got['package'] != app['package'] or app['cert'] not in certs:
        return before and dict(before, **base), f"{app['id']}: REFUSED, package {got['package']} cert {' '.join(certs)} is not the one expected"
    got['cert'] = app['cert']
    drawn = HERE / 'icons' / (app['id'] + '.png')      # for an app that has only a drawing inside
    if drawn.exists():
        got['icon'] = base64.b64encode(drawn.read_bytes()).decode()
    return dict(base, url=url, **{k: v for k, v in got.items() if v is not None}), None


def main():
    tools, ready = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else None
    apps = json.loads((HERE / 'apps.json').read_text('utf-8'))
    saved = json.loads(OUT.read_text('utf-8')) if OUT.exists() else {}
    old = {a['id']: a for a in saved.get('apps', [])}
    with ThreadPoolExecutor(3) as pool:
        made = list(pool.map(lambda a: make(a, old, tools, ready), apps['apps']))
    for _, problem in made:
        if problem:
            print(problem)
    new = {'format': 1, 'sections': apps['sections'], 'apps': [a for a, _ in made if a]}
    if {k: v for k, v in saved.items() if k != 'made'} == new:
        print('nothing new')
        return
    new['made'] = datetime.date.today().isoformat()
    OUT.write_text(json.dumps(new, ensure_ascii=False, indent=1) + '\n', 'utf-8')
    print(len(new['apps']), 'apps')


if __name__ == '__main__':
    main()
