#!/usr/bin/env python3
"""Checks an app that somebody sent in with the "Suggest an app" form, and writes the answer:

    python3 -I tools/submit.py <Android build-tools folder> <file for the answer>
    python3 -I tools/submit.py --in         after the list was made: tells whoever sent in an app that it is in the store

There is only one answer under a form: it is written anew each time (see submit.yml), also when the app comes in.

BODY: what was written in the form (or PAGE: only the address, to try it out); AUTHOR: who sent it; FORM: the form's address. Everything in them, and in the app's file, comes from
strangers: only the page's address is used, and nothing goes into the answer before `clean`. Prints "passed",
"look" (somebody has to look at it first) or "change" (the sender has to change something). Nothing comes into
the list by itself: somebody reads the page, looks whether the app suits the store, and writes apps.json.
"""
import base64, json, os, re, subprocess, sys, tempfile, urllib.error, urllib.request
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import scan                                             # noqa: E402
from make_catalog import ask, fetch, look_at            # noqa: E402

MOST = 400_000_000      # bytes
TRIAL = not os.environ.get('BODY')      # then an app that is in the store already is checked too
SIGNED = "_This answer was written by the store's program._"
LABELS = ('checks passed', 'needs a change', 'to look at', 'in the store')
APK = re.compile(r'\.(apk|xapk|apkm|apks)$', re.I)
PAGE = re.compile(r'https?://(?:www\.)?github\.com/([\w-]{1,39})/([\w.-]{1,100})')
SAID = {'INTERNET': 'the internet', 'ACCESS_FINE_LOCATION': 'the exact location', 'ACCESS_COARSE_LOCATION': 'the rough location', 'CAMERA': 'the camera',
        'RECORD_AUDIO': 'the microphone', 'READ_CONTACTS': 'the contacts', 'SEND_SMS': 'sending messages', 'READ_SMS': 'reading messages',
        'RECEIVE_SMS': 'receiving messages', 'READ_CALL_LOG': 'the list of calls', 'CALL_PHONE': 'making calls', 'MANAGE_EXTERNAL_STORAGE': 'all files',
        'SYSTEM_ALERT_WINDOW': 'drawing over other apps', 'REQUEST_INSTALL_PACKAGES': 'installing apps', 'QUERY_ALL_PACKAGES': 'seeing which apps are installed'}


def clean(s, most=100):
    """Only plain letters: no links, names of people (@), or anything else that GitHub would act on."""
    return re.sub(r'[^\w .,+()-]', ' ', str(s))[:most].strip()


def field(body, title):
    m = re.search(r'^### ' + re.escape(title) + r'\s*\n(.*?)(?=^### |\Z)', body.replace('\r', ''), re.M | re.S)
    return m[1].strip() if m else ''


NEW, OLD = re.compile(r'arm64(?:-v8a)?|v8a|64.?bit', re.I), re.compile(r'armeabi(?:-v7a)?|armv7a?|arm32|v7a|32.?bit', re.I)
CHIP = re.compile(NEW.pattern + '|' + OLD.pattern + r'|x86_64|x86|universal', re.I)
OLD_ABIS = {'armeabi-v7a', 'armeabi'}


def stem(name):
    """The name without the kind of processor: the same for the files of one app."""
    return re.sub(r'[\W_]+', '', CHIP.sub('', name)).lower()


def choose(files):
    """Which files to look at: (the main one, one for older phones or None, one for all phones or None), by their names."""
    def rank(f):
        n = f['name'].lower()
        return 'debug' in n or 'unsigned' in n, bool(re.search(r'x86|wear|watch|[-_.]tv\b', n)) and 'universal' not in n, not n.endswith('.apk'), n
    files = sorted(files, key=rank)
    files = [f for f in files if rank(f)[:2] == rank(files[0])[:2]]
    new = [f for f in files if NEW.search(f['name']) and not OLD.search(f['name'])]
    old = [f for f in files if OLD.search(f['name']) and not NEW.search(f['name'])]
    rest = [f for f in files if f not in new and f not in old]
    def mate(f):
        return next((o for o in old if stem(o['name']) == stem(f['name'])), old[0] if len(old) == 1 and len(new) < 2 else None)
    whole = next((f for f in rest if 'universal' in f['name'].lower()), rest[0] if rest else None)
    for f in new:
        if mate(f):
            return f, mate(f), whole
    if whole:
        return whole, mate(whole), None
    return (new or old)[0], None, None


def pattern(name, files, version):
    """For "file" in apps.json: fits the same file of later versions too, and no other file of this one."""
    made = ''
    # What stays as it is: the kind of processor. The version, and any other number, may change
    for part in re.split('(' + CHIP.pattern + (f'|{re.escape(version)}' if version else '') + r'|\d+(?:\.\d+)*)', name, flags=re.I):
        if not CHIP.fullmatch(part) and part == version and not re.fullmatch(r'[\d.]+', part):
            made += '.+'
        elif re.fullmatch(r'\d+(?:\.\d+)*', part):
            made += r'[\d.]+'
        else:
            made += re.escape(part).replace('\\-', '-')
    fits = [f['name'] for f in files if re.fullmatch(made, f['name'])]
    return made if fits == [name] else re.escape(name).replace('\\-', '-')


def developer(author, claims, owner, name, rel, page_of_form):
    """Whether the sender made the app, as far as GitHub shows it."""
    if not re.fullmatch(r'[A-Za-z0-9-]{1,39}', author):
        return 'not known'
    me = author.lower()
    if me == owner['login'].lower():
        return 'yes, the page is their own'
    if me in {(x or {}).get('login', '').lower() for x in (rel.get('author'), *(a.get('uploader') for a in rel['assets']))}:
        return 'yes, they put this version on the page'
    def there(address):
        try:
            return fetch('https://api.github.com/' + address)
        except urllib.error.HTTPError:
            return None
    if owner.get('type') == 'Organization' and there(f"orgs/{owner['login']}/public_members/{author}") is not None:
        return 'yes, they belong to the group that owns the page'
    if page_of_form:
        readme = json.loads(there(f'repos/{name}/readme') or b'{}').get('content', '')
        words = base64.b64decode(readme).decode('utf-8', 'replace') + '\n' + (rel.get('body') or '')
        if re.search(re.escape(page_of_form) + r'(?!\d)', words, re.I):
            return 'yes, the page of the app has a link to this form'
    if any(c.get('login', '').lower() == me for c in json.loads(there(f'repos/{name}/contributors?per_page=100') or b'[]')):
        return 'most likely, they worked on its code'
    if claims:
        return ('they say so, but GitHub does not show it. This does not keep the app out. To show it, put the address of this form '
                'into the README or the text of the newest release, then edit the form and save it')
    return 'no, somebody else sent it in'


def for_sms(tools, file):
    """Whether it can be the phone's own messaging app: Android gives such an app the SMS that come in."""
    seen = subprocess.run([tools + '/aapt2', 'dump', 'xmltree', '--file', 'AndroidManifest.xml', file], capture_output=True, text=True, errors='replace').stdout
    return '"android.provider.Telephony.SMS_DELIVER"' in seen


def check(tools, body, author):
    """The verdict and the lines of the answer."""
    where = field(body, 'Where is the app?')
    m = PAGE.search(where)
    if not m:
        return 'look', ['The checks can only read pages on github.com, so this one was not checked yet. Somebody will look at it. '
                        'If you are the developer, the quickest way is to put the APK file on GitHub, under "Releases", and to write that page into the form (press the three dots, then Edit).']
    try:
        repo = ask(f"{m[1]}/{m[2].removesuffix('.git').rstrip('.')}")
    except urllib.error.HTTPError as e:
        if e.code != 404:
            raise
        return 'change', ['This page was not found on GitHub, or it is private. Please check the address, and that everybody can open the page.']
    name = repo['full_name']
    apps = json.loads((HERE / 'apps.json').read_text('utf-8'))['apps']
    releases = [r for r in ask(name + '/releases?per_page=20') if not r['draft'] and any(APK.search(a['name']) for a in r['assets'])]
    if not releases:
        return 'change', ['There is no APK file on the "Releases" page yet. Please make a release and add the APK file to it '
                          '(on your page: Releases, Draft a new release, drop the file in, Publish). An AAB file cannot be installed by a phone.']
    rel = next((r for r in releases if not r['prerelease']), releases[0])
    files = [a for a in rel['assets'] if APK.search(a['name'])]
    file, second, whole = choose(files)
    with tempfile.TemporaryDirectory() as tmp:
        def read(f, to):
            if f['size'] > MOST:
                raise OverflowError
            fetch(f['browser_download_url'], to)
            return look_at(tools, to)
        a, b, two = tmp + '/a.apk', tmp + '/b.apk', None
        try:
            got = read(file, a)
            if second and got['abis'] and not OLD_ABIS & {*got['abis']}:     # the first is not for older phones
                try:
                    two = read(second, b)
                except Exception as e:
                    print('second file:', e, file=sys.stderr)
                if two and (two['package'] != got['package'] or not {*two['certs']} & {*got['certs']} or not OLD_ABIS & {*two['abis']}):
                    two = None
                if not two and whole:
                    file, got = whole, read(whole, a)
        except OverflowError:
            return 'look', ['The file is very large, so it was not checked by itself. Somebody will look at it.']
        except Exception as e:
            print(e, file=sys.stderr)
            return 'change', ['The APK file could not be read, or it is not signed. Please build it again as a signed release.']
        if not two:
            second = None
        if not TRIAL and any(x.get('package') == got['package'] and not x.get('play') for x in apps):
            return 'listed', ['This app is in the store already. New versions come in by themselves, within about six hours after you put them on your page.']
        harm, told, hosts, partly = scan.look(a, got['package'], got['sha1s'])
        if two:
            more = scan.look(b, two['package'], two['sha1s'])
            harm, partly = [*harm, *more[0]], partly or more[3]
            hosts = [*hosts, *(h for h in more[2] if h not in hosts)]
        web = any(n.endswith('.dex') and b'Landroid/webkit/WebView;' in x for n, x in scan._files(a))
        sms = for_sms(tools, a)
    if harm:
        return 'look', ['The virus scan found something in this file: ' + clean(', '.join(harm), 200) + '. It cannot come into the store like this. '
                        'Such scans are sometimes mistaken: if you are the developer, please write here what it could be.']
    wants = [SAID[p] for p in got['permissions'] if p in SAID]
    lines = [f"- **File:** {clean(file['name'])}, version {clean(got['version'], 30)}, {got['size'] / 1e6:.1f} MB" + (', for newer phones (64-bit)' if two else ''),
             *([f"- **File for older phones (32-bit):** {clean(second['name'])}, {two['size'] / 1e6:.1f} MB. The store gives each phone the right one"] if two else
               ['- **Older phones (32-bit):** cannot install it. A second file for them (armeabi-v7a) would be found by itself'] if got['abis'] and not OLD_ABIS & {*got['abis']} else []),
             f"- **Installs on:** phones with Android API {got['min']} or newer" + (f" ({clean(', '.join(got['abis']))})" if got['abis'] else ''),
             '- **Viruses and spyware:** nothing found' + (' (the file is too large to be scanned to the end)' if partly else ''),
             '- **Icon:** ' + ('found' if got['icon'] else 'none that the store can show. If you are the developer, please put a picture (PNG, 96 pixels or more) '
                               'as the app icon into your next version. Without it the store shows the first letter of the name'),
             '- **Can use:** ' + (', '.join(wants) or 'nothing special'),
             '- **Code for adverts:** ' + (clean(', '.join(told['ads'])) or 'none found'),
             '- **Code that counts its use:** ' + (clean(', '.join(told['counts'])) or 'none found'),
             '- **Can show web pages inside the app:** ' + ('it has the code for it' if web else 'no'),
             '- **Sent in by its developer:** ' + developer(author, field(body, 'Did you make this app?') == 'Yes', repo['owner'], name, rel, os.environ.get('FORM', ''))]
    serious = sorted(scan.SERIOUS & {*got['permissions'], *told['services']})
    if sms:
        lines.append('- **Messages:** it can be the phone\'s own messaging app (SMS), so it is normal that it reads and sends messages')
        serious = [x for x in serious if not x.endswith('_SMS')]
    if serious:
        lines.append('- **Somebody has to look closely at:** ' + clean(', '.join(serious), 200))
    if hosts:
        lines.append(f'- **Somebody has to look closely at:** {len(hosts)} web address(es) inside the file')
    if rel['prerelease']:
        lines.append('- All versions on the page are marked as test versions ("pre-release").')
    entry = {}
    for f, x, n in ((file, got, ''), (second, two, '2')):
        if x:
            plain = re.fullmatch(r'[\w.+-]{1,150}', f['name'])      # else somebody has to write it
            entry['file' + n] = pattern(f['name'], files, x['version']) if plain else clean(f['name'])
            entry['url' + n] = f['browser_download_url'] if plain else ''
    if rel['prerelease']:
        entry['prerelease'] = True
    lines += ['', '<details><summary>For the store</summary>', '', '```',
              json.dumps({'repo': name, **entry, 'package': clean(got['package'], 200), 'cert': got['certs'], 'permissions': [clean(p) for p in got['permissions']],
                          'services': told['services']}, indent=1), '```', '</details>']
    return 'passed', lines


ANSWER = {'passed': ('The checks passed', 'Now somebody looks whether the app suits the store. This is done every day. When it is in, this answer changes and the form is closed. '
                     'You do not need to do anything. Later versions come into the store by themselves.'),
          'look': ('Somebody has to look at this', ''),
          'change': ('Something has to be changed first', 'When it is done, press the three dots at the top of the form, then Edit, and save it again. The checks then start anew.'),
          'listed': ('Already in the store', '')}


def github(path, method='GET', **what):
    req = urllib.request.Request(f"https://api.github.com/repos/{os.environ['GH_REPO']}/{path}", method=method, data=json.dumps(what).encode() if what else None,
                                 headers={'User-Agent': 'kosher-apps-catalog', 'Authorization': 'Bearer ' + os.environ['GH_TOKEN'], 'Accept': 'application/vnd.github+json'})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read() or b'null')


def came_in(answer, listed):
    """The app of the list that an answer of this program is about."""
    m = re.search(r'```\n(\{.*?\n\})\n```', answer, re.S)
    try:
        sent = json.loads(m[1]) if m else {}
    except ValueError:
        return None
    return next((a for a in listed if a.get('cert') and a['package'] == sent.get('package') and a['cert'] in sent.get('cert', [])), None)


def tell():
    listed = json.loads((HERE.parent / 'app/src/main/assets/catalog.json').read_text('utf-8'))['apps']
    for form in github('issues?state=open&per_page=100'):
        labels = [x['name'] for x in form['labels']]
        if 'pull_request' in form or not {'checks passed', 'to look at'} & {*labels}:
            continue
        try:
            said = [c for c in github(f"issues/{form['number']}/comments?per_page=100") if c['user']['login'] == 'github-actions[bot]' and SIGNED in c['body']]
            app = said and came_in(said[-1]['body'], listed)
            if not app:
                continue
            text = [f"### {clean(app['name'])} is in the store", '', 'Thank you for sending it in. Phones show it after they next download the list of apps.', '',
                    'New versions come in by themselves, within about six hours after they are on the page. Nothing has to be sent in again.', '', SIGNED]
            github(f"issues/comments/{said[-1]['id']}", 'PATCH', body='\n'.join(text))
            github(f"issues/{form['number']}/labels", 'PUT', labels=[x for x in labels if x not in LABELS] + ['in the store'])
            github(f"issues/{form['number']}", 'PATCH', state='closed', state_reason='completed')
            print(f"form {form['number']}: {app['id']} is in the store")
        except OSError as e:
            print(f"form {form['number']}: {e}")


def main():
    if sys.argv[1:] == ['--in']:
        return tell()
    verdict, lines = 'look', ['The checks did not work this time. Somebody will look at it.']
    try:
        verdict, lines = check(sys.argv[1], os.environ.get('BODY') or '### Where is the app?\n' + os.environ.get('PAGE', ''), os.environ.get('AUTHOR', ''))
    except Exception as e:
        print('problem:', e, file=sys.stderr)
    title, after = ANSWER[verdict]
    Path(sys.argv[2]).write_text('\n'.join([f'### {title}', '', *lines, '', after, '', SIGNED]) + '\n', 'utf-8')
    print(verdict)


if __name__ == '__main__':
    main()
