"""Looks for harmful things in an app's file, before it comes into the list. Used by make_catalog.py.

- ClamAV, a free virus scanner, with its newest signatures (fetched when first needed). A harmless test file made
  for this (EICAR) must be found first: a scanner that finds nothing at all is broken.
- The list of known spying apps ("stalkerware") of Echap: https://github.com/AssoEchap/stalkerware-indicators (CC-BY).
- Web addresses inside the file that belong to indecent or gambling sites.
- Code of advertising and usage-counting companies: not harmful, but told on the app's page.
No scan finds everything.
"""
import hashlib, io, os, re, shutil, subprocess, tempfile, threading, time, urllib.request, zipfile
from pathlib import Path

SPIES = 'https://raw.githubusercontent.com/AssoEchap/stalkerware-indicators/master/ioc.yaml'

ADS = {'Google AdMob': ('com.google.android.gms.ads.AdActivity', 'com.google.android.gms.ads.MobileAds'),
       'Facebook': ('com.facebook.ads.',), 'Unity Ads': ('com.unity3d.ads.', 'com.unity3d.services.ads.'), 'AppLovin': ('com.applovin.',),
       'ironSource': ('com.ironsource.',), 'Start.io': ('com.startapp.',), 'Vungle': ('com.vungle.',), 'InMobi': ('com.inmobi.',),
       'Mintegral': ('com.mbridge.',), 'Pangle': ('com.bytedance.sdk.openadsdk.',), 'Chartboost': ('com.chartboost.',),
       'AdColony': ('com.adcolony.',)}
COUNTS = {'Google Analytics': ('com.google.android.gms.measurement.AppMeasurementReceiver',), 'Crashlytics': ('com.google.firebase.crashlytics.',),
          'Facebook': ('com.facebook.appevents.',), 'OneSignal': ('com.onesignal.',), 'AppsFlyer': ('com.appsflyer.',), 'Adjust': ('com.adjust.sdk.',),
          'Mixpanel': ('com.mixpanel.',), 'Amplitude': ('com.amplitude.',), 'Sentry': ('io.sentry.',), 'PostHog': ('com.posthog.',)}

HOST = re.compile(rb'https?://([a-zA-Z0-9.-]{4,100})')
BAD_HOST = re.compile(r'porn|xxx|xvideo|xnxx|xhamster|(?<!es)(?<!us)(?<!dle)sex(?!agesimal)|hentai|escort|onlyfans|redtube|brazzers|nudes?\b|casino|gambl|poker|slots\b|1xbet|bet365|betting', re.I)

# What a newer version may not begin to ask for without somebody having looked at it
SERIOUS = {'SEND_SMS', 'READ_SMS', 'RECEIVE_SMS', 'READ_CALL_LOG', 'WRITE_CALL_LOG', 'PROCESS_OUTGOING_CALLS', 'WRITE_SECURE_SETTINGS',
           'accessibility', 'device-admin', 'notification-listener'}
SERVICES = {'android.permission.BIND_ACCESSIBILITY_SERVICE': 'accessibility', 'android.permission.BIND_DEVICE_ADMIN': 'device-admin',
            'android.permission.BIND_NOTIFICATION_LISTENER_SERVICE': 'notification-listener'}

_lock = threading.Lock()
_ready = None


def _run(*what):
    return subprocess.run(what, capture_output=True, text=True)


def _start():
    """Starts the scanner, with the newest signatures, and tries it out. Returns its settings file."""
    if not shutil.which('clamd') or not shutil.which('clamdscan'):
        _run('sudo', 'apt-get', 'install', '-y', '-q', 'clamav', 'clamav-daemon', 'clamdscan')
        _run('sudo', 'systemctl', 'stop', 'clamav-daemon.socket', 'clamav-daemon', 'clamav-freshclam')
    d = Path(tempfile.mkdtemp(prefix='scan'))
    data = d / 'signatures'
    data.mkdir()
    (d / 'fresh.conf').write_text(f'DatabaseDirectory {data}\nDatabaseMirror database.clamav.net\nDatabaseOwner {os.environ.get("USER", "root")}\n')
    got = _run('freshclam', '--stdout', f'--config-file={d}/fresh.conf')
    if not any(data.glob('daily.c?d')) or not any(data.glob('main.c?d')):
        raise IOError('no virus signatures: ' + got.stdout[-300:].replace('\n', ' / '))
    conf = d / 'clamd.conf'
    # The largest app is about 400 MB; what is over the limits is told, not passed over in silence
    conf.write_text(f'DatabaseDirectory {data}\nLocalSocket {d}/socket\nForeground yes\nMaxFileSize 2000M\nMaxScanSize 3900M\nStreamMaxLength 2000M\n'
                    'MaxFiles 200000\nMaxRecursion 20\nMaxScanTime 900000\nReadTimeout 1000\nAlertExceedsMax yes\n')
    subprocess.Popen(['clamd', '-c', str(conf)], stdout=open(d / 'log', 'w'), stderr=subprocess.STDOUT)
    for _ in range(180):
        time.sleep(1)
        if (d / 'socket').exists():
            break
    test = d / 'test.apk'
    with zipfile.ZipFile(test, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr('assets/x.com', 'X5O!P%@AP[4\\PZX54(P^)7CC)7}$' + 'EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*')
    if not _viruses(conf, test):
        raise IOError('the virus scanner does not work')
    with urllib.request.urlopen(SPIES, timeout=60) as r:
        text = r.read().decode()
    spies = {x.lower() for x in re.findall(r'^\s*-\s+([\w.]+)\s*$', text, re.M)}     # package names, and SHA-1s of certificates
    if len(spies) < 500 or 'com.mxspy' not in spies:
        raise IOError('the list of spying apps is not as it was')
    return conf, spies


def _viruses(conf, file):
    p = _run('clamdscan', '-c', str(conf), '--fdpass', '--no-summary', '--allmatch', str(file))
    if p.returncode not in (0, 1):
        raise IOError('not scanned: ' + (p.stdout + p.stderr)[-300:].replace('\n', ' / '))
    return sorted(set(re.findall(r': (.+) FOUND$', p.stdout, re.M)))


def _files(file):
    """Everything in an APK, or in the APKs of a bundle."""
    with zipfile.ZipFile(file) as z:
        for n in z.namelist():
            if n.lower().endswith('.apk'):
                yield n, z.read(n)      # an app inside an app, too
                try:
                    yield from _files(io.BytesIO(z.read(n)))
                except zipfile.BadZipFile:
                    pass
            elif not n.endswith(('/', '.png', '.jpg', '.webp', '.ogg', '.mp3', '.ttf', '.otf')):
                yield n, z.read(n)


def inside(file):
    """Which companies' code is in it, which special services it has, and which bad web addresses."""
    ads, counts, services, hosts = set(), set(), set(), set()
    for n, b in _files(file):
        if n.endswith('AndroidManifest.xml') or re.search(r'classes\d*\.dex$', n):
            wide = n.endswith('.xml')
            for table, found in ((ADS, ads), (COUNTS, counts)):
                for who, names in table.items():
                    if any(x.encode() in b or x.encode('utf-16-le') in b if wide else b'L' + x.replace('.', '/').encode() in b for x in names):
                        found.add(who)
            if wide:
                services |= {v for k, v in SERVICES.items() if k.encode() in b or k.encode('utf-16-le') in b}
        hosts |= {h.decode().lower() for h in HOST.findall(b) if BAD_HOST.search(h.decode())}
    return sorted(ads), sorted(counts), sorted(services), sorted(hosts)


def look(file, package, sha1s):
    """What is harmful in a file (nothing: an empty list), and what else there is to tell."""
    global _ready
    with _lock:
        if _ready is None:
            try:
                _ready = _start()
            except Exception as e:
                _ready = e
    if isinstance(_ready, Exception):
        raise IOError(f'no scan: {_ready}')
    conf, spies = _ready
    harm = ['known spying app: ' + x for x in [package, *sha1s] if x.lower() in spies]
    found = _viruses(conf, file)
    harm += [x for x in found if not x.startswith('Heuristics.Limits.Exceeded')]
    ads, counts, services, hosts = inside(file)
    return harm, {'ads': ads, 'counts': counts, 'services': services}, hosts, len(harm) < len(found)
