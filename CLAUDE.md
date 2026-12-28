# CLAUDE.md

**Kosher Apps** (package `org.kosherapps`, own key): an Android app store with a hand-picked list of heimish apps and apps made for a frum user. By design: no browser, no links, no adverts, no pictures except app icons. Plain Java, no libraries, Android 5 and up; made to work with keys on small phones (240×320 and 320×403 dp) and on smartphones.

## The list

- `tools/apps.json` is written by hand: id, name, maker, section, about, `package`, `cert` (SHA-256 of the maker's signing certificate) and where the file is: `url` (a fixed address), or also `repo` + `file` (GitHub's newest release with a file name matching the pattern; `url` is then only the last one known). `play: true`: only in Google Play, nothing is downloaded. `keypad`: the maker says it works with keys. `other`: a Hebrew name, for the search. `more`: lines for the "More details" page, from the maker's own page, in our words. `credit`: whose work it is built on. `notes`: what to know before installing (adverts, payment, pictures). `file2` + `url2`: a second file with the same package name and certificate for another kind of processor (`second` in the list). `prerelease: true`: the maker publishes only test versions. `maker` must be spelled the same in all of a maker's apps.
- `tools/make_catalog.py` downloads each file, reads it with aapt2 and apksigner, and writes `app/src/main/assets/catalog.json`. A file with another package name or certificate is refused and the old entry stays. To add an app: write it without `cert`, run the script, check what it prints, then fill in `package` and `cert`. `tools/icons/<id>.png` (96 px) is for apps whose icon is only a drawing (drawn once with Android's own AdaptiveIconDrawable). The date and the text of the maker's release become `released` and `news` (cleaned of links and of lines about installing). Icons are made smaller with Pillow, if it is there: the phones download the whole list each time.
- `catalog.yml` runs it every six hours and after each build of the store (what it printed, such as refused files, is on the `list-log` branch) and pushes the new list; the phones download it from `raw.githubusercontent.com` (`Catalog.ADDRESS`). If its form ever changes, old stores must still read it: raise `format` only with a new address.
- `tools/free.txt` (package names): apps with a free licence that F-Droid has. `share_free.py` puts F-Droid's APK and its source on the `free-apps` release; the app's entry then has `repo` = this repository. F-Droid signs with its own key, so such a copy doesn't update one from Google Play.
- Left out on purpose: open chats and discussion forums (JTech Forums is in, with a note that nobody checks what is written there), browsers, filters and device managers, other stores, apps with texts nobody checked, copies of others' apps, general apps that only happen to be kosher.
- Finding apps: many makers' pages can't be found by the app's name; search the words of their README, and look at a maker's other repositories. Makers move: when a file is no longer found, look for the new page.
- `tools/look.txt` (makers or repositories): `look.yml` prints what their newest releases hold, to `found.txt` on the `look` branch. Nothing is added by itself. It also lists the apps in F-Droid that have to do with Yiddishkeit.
- Only files from the makers' own pages on GitHub, or free ones as above. Not APKMirror (doesn't allow other apps to download) or Uptodown (terms forbid it), and no copies uploaded by others.

## Files (app/src/main/java/org/kosherapps)

- `Net.java`: https only, only GitHub's hosts, redirects checked too. A broken download goes on where it stopped.
- `Catalog.java`, `App.java`: the list (the newer of the one inside the APK and the downloaded one), search (`match`: 0 name, 1 maker, 2 description, 3 details; `sound` evens out spellings: Kalj = CalJ), comparing versions.
- `Phone.java`: whether an app fits (Android version, processor, Google Play there), what is installed. `state`: some makers (also our Kivy apps) never change the version number; then the installed file's SHA-256 is compared with the list's.
- `Installer.java`: download, check (package, certificate, not older), PackageInstaller. An app on the phone with another certificate (e.g. from Google Play) is not updated from here (`OTHER`).
- `DownloadService.java`: foreground service while downloading. `Updates.java`: looks twice a day (JobScheduler); pref `auto` 0 off, 1 tell, 2 install (Android 12+ only; Android still asks if the app wasn't installed by this store or targets an old Android). Not on Shabbos or Yom Tov, from 2 pm the day before.
- `StoreActivity.java`: the one screen and the keys. Tabs Apps (sections, then the longer lists), Makers, My apps, Settings; every list of apps is sorted by name, whatever the order in `apps.json`. Apps only in Google Play are among the others if the phone has it; if not, in a section of their own at the end (pref `play`).

## Building

Every push runs `build-apk.yml`; from `main` the signed APK replaces the `apk-latest` release. The key is the secret `SIGNING_KEY`, never in git. The version number is the run number + 200. The store updates itself through its own list once it has an entry there.
