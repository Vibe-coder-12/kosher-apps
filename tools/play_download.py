#!/usr/bin/env python3
"""
Downloads APKs from Google Play for apps that the store currently only links to
Google Play, then uploads them to a GitHub release so that the store can install
them directly, without needing Google Play on the phone.

Usage:
    python3 -I tools/play_download.py <build-tools-dir> [options]

Options:
    --downloader <path>   Path to gplay-apk-downloader directory
    --package <pkg>       Process only this package (can be repeated)
    --dry-run             Show what would be done, without downloading
    --skip-upload         Download and extract cert but don't upload to GitHub

Setup:
    1. Clone and set up gplay-apk-downloader (the "extension" branch):
         git clone -b extension https://github.com/alltechdev/gplay-apk-downloader.git
         cd gplay-apk-downloader && bash setup.sh

    2. Authenticate with a Google account (a throwaway one is recommended):
         cd gplay-apk-downloader && ./gplay auth-account --browser
       Or set GPLAY_TOKEN (an aas_et token) instead.

    3. Set environment variables:
         GPLAY_DIR    Path to gplay-apk-downloader (or use --downloader)
         GH_TOKEN     GitHub token with contents:write (for uploading)
         GH_REPO      owner/repo (detected automatically in GitHub Actions)

    The tool adds "url", "cert", and "direct": true to each Play app's entry
    in apps.json.  The existing make_catalog.py pipeline then processes them
    like any other app that has a download URL.

    Re-signed APKs (from merged App Bundles) have a different certificate from
    the original Play Store version.  A phone that already has the app from
    Google Play will need to remove it before installing the store's copy.
"""

import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
APPS_JSON = HERE / "apps.json"
RELEASE_TAG = "play-apps"


def main():
    if len(sys.argv) < 2 or sys.argv[1] in ("-h", "--help"):
        print(__doc__.strip())
        sys.exit(0 if sys.argv[1:] == ["--help"] else 1)

    build_tools = Path(sys.argv[1])
    apksigner = find_apksigner(build_tools)
    if not apksigner:
        die(f"apksigner not found in {build_tools}")

    gplay_dir, only, dry_run, skip_upload = parse_args()

    if not dry_run and not skip_upload and not os.environ.get("GH_TOKEN"):
        die("GH_TOKEN is required for uploading (or use --skip-upload)")

    gplay_py, gplay_python = find_gplay(gplay_dir)
    if not gplay_py:
        die("gplay-apk-downloader not found.  Set GPLAY_DIR, use --downloader,"
            " or clone it to ~/gplay-apk-downloader or /tmp/gplay")

    with open(APPS_JSON) as f:
        data = json.load(f)

    play_apps = [
        a for a in data["apps"]
        if a.get("play") and not a.get("direct")
        and (not only or a["package"] in only)
    ]
    if not play_apps:
        print("Nothing to do: no matching play-only apps")
        return

    print(f"{len(play_apps)} play-only app(s) to process")
    if dry_run:
        for a in play_apps:
            print(f"  {a['name']}  ({a['package']})")
        return

    if not skip_upload:
        ensure_release()

    work = Path(tempfile.mkdtemp(prefix="play-apks-"))
    ok = skip = fail = 0
    try:
        for app in play_apps:
            result = process(app, gplay_python, gplay_py, apksigner, work, skip_upload)
            if result == "ok":
                ok += 1
            elif result == "skip":
                skip += 1
            else:
                fail += 1
    finally:
        shutil.rmtree(work, ignore_errors=True)

    if ok > 0:
        with open(APPS_JSON, "w") as f:
            json.dump(data, f, indent=1, ensure_ascii=False)
            f.write("\n")

    print(f"\nDone: {ok} added, {skip} skipped, {fail} failed")


def process(app, gplay_python, gplay_py, apksigner, work, skip_upload):
    pkg = app["package"]
    app_id = app["id"]
    print(f"\n--- {app['name']} ({pkg}) ---")

    apk = work / f"{app_id}.apk"
    try:
        # Already on the release?
        if not skip_upload:
            url = asset_url(f"{app_id}.apk")
            if url:
                print(f"  Already on release")
                if "cert" in app and app.get("direct"):
                    return "skip"
                # Need the cert: download the existing asset
                run(["gh", "release", "download", RELEASE_TAG,
                     "--pattern", f"{app_id}.apk",
                     "--dir", str(work), "--skip-existing", "--clobber"])
                cert = extract_cert(apksigner, str(apk))
                if not cert:
                    print(f"  Could not read cert from existing asset")
                    return "fail"
                app["url"] = url
                app["cert"] = cert
                app["direct"] = True
                print(f"  cert {cert[:16]}...")
                return "ok"

        # Download from Google Play
        print(f"  Downloading...")
        success, merged = download(gplay_python, gplay_py, pkg, apk, work)
        if not success:
            return "fail"

        # Extract signing certificate
        cert = extract_cert(apksigner, str(apk))
        if not cert:
            print(f"  Could not extract cert")
            return "fail"

        # Upload
        if skip_upload:
            print(f"  cert {cert[:16]}... {'(merged) ' if merged else ''}(not uploaded)")
            app["cert"] = cert
            app["direct"] = True
            if merged:
                app["merged"] = True
            elif "merged" in app:
                del app["merged"]
            return "ok"

        url = upload(str(apk), f"{app_id}.apk")
        if not url:
            return "fail"

        app["url"] = url
        app["cert"] = cert
        app["direct"] = True
        if merged:
            app["merged"] = True
        elif "merged" in app:
            del app["merged"]
        print(f"  OK  cert {cert[:16]}...{' (merged)' if merged else ''}")
        return "ok"

    except Exception as e:
        print(f"  ERROR: {e}")
        return "fail"
    finally:
        for f in work.glob(f"{app_id}*"):
            f.unlink(missing_ok=True)


# ---------------------------------------------------------------------------
# Download from Google Play
# ---------------------------------------------------------------------------

def download(python, script, package, output, work):
    """Try gplay-apk-downloader, then fall back to gpapi.
    Returns (True, merged) on success, (False, False) on failure."""
    merged = try_gplay_downloader(python, script, package, output, work)
    if merged is not None:
        return True, merged
    if try_gpapi(package, output):
        return True, False
    print(f"  Could not download {package}")
    return False, False


def try_gplay_downloader(python, script, package, output, work):
    """Download using gplay-apk-downloader CLI.
    Returns True if merged, False if single APK, None if failed."""
    for args in [
        [str(python), str(script), "download", package,
         "--merge", "--arch", "arm64", "-o", str(work)],
        [str(python), str(script), "download", package,
         "--merge", "-o", str(work)],
    ]:
        try:
            r = subprocess.run(args, capture_output=True, text=True, timeout=600,
                               cwd=str(script.parent))
            merged_candidates = [
                work / f"{package}_merged.apk",
                work / f"{package}-merged.apk",
            ]
            plain_candidates = [
                work / f"{package}.apk",
            ]
            for f in sorted(work.glob("*.apk"), key=lambda p: p.stat().st_mtime, reverse=True):
                if package.replace(".", "") in f.name.replace(".", "") or f.stem == package:
                    if "merge" in f.name.lower():
                        merged_candidates.insert(0, f)
                    else:
                        plain_candidates.insert(0, f)

            for c in merged_candidates:
                if c.exists() and c.stat().st_size > 1000:
                    if c != output:
                        c.rename(output)
                    return True  # merged

            for c in plain_candidates:
                if c.exists() and c.stat().st_size > 1000:
                    if c != output:
                        c.rename(output)
                    return False  # single APK, not merged

            if r.returncode != 0 and r.stderr:
                err = r.stderr.strip().splitlines()[0][:120]
                print(f"  gplay: {err}")
        except subprocess.TimeoutExpired:
            print(f"  gplay: timed out")
        except FileNotFoundError:
            break  # python or script not found
    return None  # failed


def try_gpapi(package, output):
    """Direct download using the gpapi library (fallback)."""
    try:
        from gpapi.googleplay import GooglePlayAPI
    except ImportError:
        return False

    token_file = Path.home() / ".gplay-auth.json"
    if not token_file.exists():
        token = os.environ.get("GPLAY_TOKEN")
        gsf = os.environ.get("GPLAY_GSF")
        if not token or not gsf:
            return False
    else:
        import json as _json
        auth = _json.loads(token_file.read_text())
        token = auth.get("authSubToken") or auth.get("auth_sub_token", "")
        gsf = auth.get("gsfId") or auth.get("gsf_id", "")
        if not token or not gsf:
            return False

    try:
        api = GooglePlayAPI(locale="en_US", timezone="UTC")
        api.login(gsfId=int(gsf), authSubToken=token)
        dl = api.download(package)
        with open(output, "wb") as f:
            for chunk in dl.get("file", {}).get("data", b""):
                f.write(chunk)
        return output.exists() and output.stat().st_size > 1000
    except Exception as e:
        print(f"  gpapi: {e}")
        return False


# ---------------------------------------------------------------------------
# Certificate extraction
# ---------------------------------------------------------------------------

def extract_cert(apksigner, apk):
    """SHA-256 of the signing certificate, lowercase hex without colons."""
    # Try apksigner first
    try:
        r = subprocess.run([apksigner, "verify", "--print-certs", apk],
                           capture_output=True, text=True, timeout=60)
        for line in r.stdout.splitlines():
            if "SHA-256" in line and "digest" in line.lower():
                raw = line.split(":")[-1].strip().lower().replace(" ", "")
                if len(raw) == 64 and all(c in "0123456789abcdef" for c in raw):
                    return raw
    except (subprocess.TimeoutExpired, FileNotFoundError):
        pass

    # Fallback: keytool
    try:
        r = subprocess.run(["keytool", "-printcert", "-jarfile", apk],
                           capture_output=True, text=True, timeout=60)
        for line in r.stdout.splitlines():
            if "SHA256:" in line or "SHA-256:" in line:
                raw = re.sub(r"[^0-9a-fA-F]", "",
                             line.split(":", 1)[-1]).lower()
                if len(raw) == 64:
                    return raw
    except (subprocess.TimeoutExpired, FileNotFoundError):
        pass

    return None


# ---------------------------------------------------------------------------
# GitHub releases
# ---------------------------------------------------------------------------

def ensure_release():
    r = subprocess.run(["gh", "release", "view", RELEASE_TAG],
                       capture_output=True, text=True)
    if r.returncode != 0:
        print(f"Creating release '{RELEASE_TAG}'...")
        run(["gh", "release", "create", RELEASE_TAG,
             "--title", "Play Store APKs",
             "--notes", "APKs downloaded from Google Play for direct installation."])


def asset_url(name):
    """Download URL of an existing release asset, or None."""
    repo = repo_name()
    if not repo:
        return None
    r = subprocess.run(
        ["gh", "release", "view", RELEASE_TAG, "--json", "assets"],
        capture_output=True, text=True)
    if r.returncode != 0:
        return None
    try:
        assets = json.loads(r.stdout).get("assets", [])
        for a in assets:
            if a.get("name") == name:
                return f"https://github.com/{repo}/releases/download/{RELEASE_TAG}/{name}"
    except (json.JSONDecodeError, KeyError):
        pass
    return None


def upload(path, name):
    r = subprocess.run(
        ["gh", "release", "upload", RELEASE_TAG, f"{path}#{name}", "--clobber"],
        capture_output=True, text=True)
    if r.returncode != 0:
        print(f"  Upload failed: {r.stderr.strip()[:120]}")
        return None
    repo = repo_name()
    return f"https://github.com/{repo}/releases/download/{RELEASE_TAG}/{name}"


def repo_name():
    repo = os.environ.get("GH_REPO")
    if repo:
        return repo
    r = subprocess.run(
        ["gh", "repo", "view", "--json", "nameWithOwner", "-q", ".nameWithOwner"],
        capture_output=True, text=True)
    return r.stdout.strip() or None


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def find_apksigner(build_tools):
    for name in ("apksigner", "apksigner.bat"):
        p = build_tools / name
        if p.exists():
            return str(p)
    return None


def find_gplay(override):
    """Return (script_path, python_path) or (None, None)."""
    dirs = []
    if override:
        dirs.append(Path(override))
    env = os.environ.get("GPLAY_DIR")
    if env:
        dirs.append(Path(env))
    dirs += [Path("/tmp/gplay"), Path.home() / "gplay-apk-downloader"]

    for d in dirs:
        script = d / "gplay-downloader.py"
        if not script.exists():
            continue
        venv_py = d / ".venv" / "bin" / "python3"
        if not venv_py.exists():
            venv_py = d / ".venv" / "Scripts" / "python.exe"  # Windows
        py = str(venv_py) if venv_py.exists() else sys.executable
        return script, py
    return None, None


def parse_args():
    gplay_dir = None
    only = set()
    dry_run = False
    skip_upload = False
    i = 2
    while i < len(sys.argv):
        a = sys.argv[i]
        if a == "--downloader" and i + 1 < len(sys.argv):
            gplay_dir = sys.argv[i + 1]
            i += 2
        elif a == "--package" and i + 1 < len(sys.argv):
            only.add(sys.argv[i + 1])
            i += 2
        elif a == "--dry-run":
            dry_run = True
            i += 1
        elif a == "--skip-upload":
            skip_upload = True
            i += 1
        else:
            i += 1
    return gplay_dir, only, dry_run, skip_upload


def run(args):
    subprocess.run(args, check=True, capture_output=True, text=True)


def die(msg):
    print(f"Error: {msg}", file=sys.stderr)
    sys.exit(1)


if __name__ == "__main__":
    main()
