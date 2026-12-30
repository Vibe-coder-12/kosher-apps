#!/usr/bin/env python3
"""Checks an app that somebody sent in with the "Suggest an app" form, and writes the answer:

    python3 -I tools/submit.py <Android build-tools folder> <file for the answer>

BODY: what was written in the form (or PAGE: only the address, to try it out); AUTHOR: who sent it. Everything in them, and in the app's file, comes from
strangers: only the page's address is used, and nothing goes into the answer before `clean`. Prints "passed",
"look" (somebody has to look at it first) or "change" (the sender has to change something). Nothing comes into
the list by itself: somebody reads the page, looks whether the app suits the store, and writes apps.json.
"""
import json, os, re, sys, tempfile, urllib.error
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import scan                                             # noqa: E402
from make_catalog import ask, fetch, look_at            # noqa: E402

MOST = 400_000_000      # bytes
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


def best(files):
    """The one file for most phones, when there are several for different processors."""
    def rank(f):
        n = f['name'].lower()
        return ('debug' in n, not n.endswith('.apk'), 'x86' in n, 'universal' not in n, bool(re.search(r'v7a|armeabi|arm64|v8a', n)), 'v8a' not in n and 'arm64' not in n, n)
    return min(files, key=rank)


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
    file = best([a for a in rel['assets'] if APK.search(a['name'])])
    if file['size'] > MOST:
        return 'look', ['The file is very large, so it was not checked by itself. Somebody will look at it.']
    with tempfile.TemporaryDirectory() as tmp:
        fetch(file['browser_download_url'], tmp + '/a.apk')
        try:
            got = look_at(tools, tmp + '/a.apk')
        except Exception as e:
            print(e, file=sys.stderr)
            return 'change', ['The APK file could not be read, or it is not signed. Please build it again as a signed release.']
        if any(a.get('package') == got['package'] and not a.get('play') for a in apps):
            return 'listed', ['This app is in the store already. New versions come in by themselves, within about six hours after you put them on your page.']
        harm, told, hosts, partly = scan.look(tmp + '/a.apk', got['package'], got['sha1s'])
        web = any(n.endswith('.dex') and b'Landroid/webkit/WebView;' in b for n, b in scan._files(tmp + '/a.apk'))
    if harm:
        return 'look', ['The virus scan found something in this file: ' + clean(', '.join(harm), 200) + '. It cannot come into the store like this. '
                        'Such scans are sometimes mistaken: if you are the developer, please write here what it could be.']
    wants = [SAID[p] for p in got['permissions'] if p in SAID]
    lines = [f"- **File:** {clean(file['name'])}, version {clean(got['version'], 30)}, {got['size'] / 1e6:.1f} MB",
             f"- **Installs on:** phones with Android API {got['min']} or newer" + (f" ({clean(', '.join(got['abis']))})" if got['abis'] else ''),
             '- **Viruses and spyware:** nothing found' + (' (the file is too large to be scanned to the end)' if partly else ''),
             '- **Icon:** ' + ('found' if got['icon'] else 'none that the store can show. If you are the developer, please put a picture (PNG, 96 pixels or more) '
                               'as the app icon into your next version. Without it the store shows the first letter of the name'),
             '- **Can use:** ' + (', '.join(wants) or 'nothing special'),
             '- **Code for adverts:** ' + (clean(', '.join(told['ads'])) or 'none found'),
             '- **Code that counts its use:** ' + (clean(', '.join(told['counts'])) or 'none found'),
             '- **Can show web pages inside the app:** ' + ('it has the code for it' if web else 'no'),
             '- **Sent in by its developer:** ' + ('yes, from the same GitHub account' if author.lower() == m[1].lower() or author.lower() == repo['owner']['login'].lower() else 'not from the same GitHub account')]
    serious = sorted(scan.SERIOUS & {*got['permissions'], *told['services']})
    if serious:
        lines.append('- **Somebody has to look closely at:** ' + clean(', '.join(serious), 200))
    if hosts:
        lines.append(f'- **Somebody has to look closely at:** {len(hosts)} web address(es) inside the file')
    if rel['prerelease']:
        lines.append('- All versions on the page are marked as test versions ("pre-release").')
    lines += ['', '<details><summary>For the store</summary>', '', '```',
              json.dumps({'repo': name, 'file': clean(file['name']), 'package': clean(got['package'], 200), 'cert': got['certs'], 'permissions': [clean(p) for p in got['permissions']],
                          'services': told['services']}, indent=1), '```', '</details>']
    return 'passed', lines


ANSWER = {'passed': ('The checks passed', 'Now somebody looks whether the app suits the store. This is done once a week, and the answer comes here. '
                     'You do not need to do anything. When it is in, later versions come into the store by themselves.'),
          'look': ('Somebody has to look at this', ''),
          'change': ('Something has to be changed first', 'When it is done, press the three dots at the top of the form, then Edit, and save it again. The checks then start anew.'),
          'listed': ('Already in the store', '')}


def main():
    verdict, lines = 'look', ['The checks did not work this time. Somebody will look at it.']
    try:
        verdict, lines = check(sys.argv[1], os.environ.get('BODY') or '### Where is the app?\n' + os.environ.get('PAGE', ''), os.environ.get('AUTHOR', ''))
    except Exception as e:
        print('problem:', e, file=sys.stderr)
    title, after = ANSWER[verdict]
    Path(sys.argv[2]).write_text('\n'.join([f'### {title}', '', *lines, '', after, '', '_This answer was written by the store\'s program._']) + '\n', 'utf-8')
    print(verdict)


if __name__ == '__main__':
    main()
