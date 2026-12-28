#!/usr/bin/env python3
"""Puts apps with a free licence on this repository's "free-apps" release, with their source code.

For the packages in free.txt, which F-Droid has and whose licence lets anyone pass them on: the newest APK
that F-Droid built, and the source it was built from, as such licences ask. Needs gh and GH_TOKEN.
"""
import json, re, subprocess, sys, tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from make_catalog import fetch      # noqa: E402

TAG = 'free-apps'
NOTES = ('Apps with a free licence (such as the GPL), exactly as F-Droid (f-droid.org) built and signed them, '
         'each with the source code it was built from. They belong to their makers.')


def gh(*args, check=True):
    return subprocess.run(['gh', *args], capture_output=True, text=True, check=check)


def main():
    seen = gh('release', 'view', TAG, '--json', 'assets', check=False)
    if seen.returncode:
        gh('release', 'create', TAG, '--title', 'Free apps', '--notes', NOTES, '--latest=false')
    have = {a['name'] for a in json.loads(seen.stdout)['assets']} if not seen.returncode else set()
    packages = (HERE / 'free.txt').read_text('utf-8').split()
    for n in have:       # apps no longer in free.txt
        if n.split('_')[0] not in packages:
            gh('release', 'delete-asset', TAG, n, '-y')
    for package in packages:
        try:
            code = json.loads(fetch(f'https://f-droid.org/api/v1/packages/{package}'))['suggestedVersionCode']
            names = [f'{package}_{code}_src.tar.gz', f'{package}_{code}.apk']      # the source first
            with tempfile.TemporaryDirectory() as tmp:
                for n in names:
                    if n not in have:
                        fetch(f'https://f-droid.org/repo/{n}', f'{tmp}/{n}')
                        gh('release', 'upload', TAG, f'{tmp}/{n}')
                        print('added', n)
            for n in have:       # older versions
                if re.fullmatch(re.escape(package) + r'_\d+(_src\.tar\.gz|\.apk)', n) and n not in names:
                    gh('release', 'delete-asset', TAG, n, '-y')
        except Exception as e:
            print(f'{package}: {e} {getattr(e, "stderr", "") or ""}')


if __name__ == '__main__':
    main()
