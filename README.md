<p align="center"><img src="icon.png" width="96" alt="The Kosher Apps icon"></p>
<h1 align="center">Kosher Apps</h1>
<p align="center">An app store for Android with apps for the frum community:<br>
siddurim, zmanim, shiurim, kashrus, music, news, maps, keyboards and tools.</p>
<p align="center"><b><a href="https://github.com/Vibe-coder-12/kosher-apps/releases/download/apk-latest/KosherApps.apk">⬇ Download Kosher Apps</a></b><br>
Free · Android 5 or newer · smartphones and keypad phones · less than 1 MB</p>

<p align="center">
<img src="docs/home.png" width="24%" alt="The first page, with a coloured tile for each section">
<img src="docs/list.png" width="24%" alt="The list of zmanim apps, each with an Install button">
<img src="docs/app.png" width="24%" alt="The page of one app, with its details and safety scan">
<img src="docs/search.png" width="24%" alt="A search for siddur">
</p>

The store has more than 250 apps that you can install, made by heimish developers or adapted for a frum
home. Most apps from Google Play can be installed directly, even on phones without Google Play.
(Some of these were re-packaged and may not work on every phone; for those, the store shows an option to get the original from Google Play if the phone has it)
The store itself has no adverts, no links and no browser, and it does not need Google Play or an account.

## How to install

1. On your phone, open the [download link](https://github.com/Vibe-coder-12/kosher-apps/releases/download/apk-latest/KosherApps.apk).
2. Open the downloaded file, `KosherApps.apk`. If Android asks, allow your browser to install apps.
3. Open Kosher Apps, choose an app and press **Install**. The first time, Android asks you to allow Kosher Apps to install apps.

After that, the store updates itself like any other app in it.

## What it does

- **Sections and search**, in English and Hebrew. The search also understands other spellings.
- **Shows what works on your phone.** Every app's page says whether it fits your phone, its size and what it can use.
- **Choose which apps to show:** made for your phone, works with a keypad, no internet, small, and more.
- **Updates** with one press. You can also get a notification, or on Android 12 and newer let the store install updates by itself where Android allows it.
- **Similar apps, all developers, and new apps**, each in a list of its own.
- **Shabbos and Yom Tov:** the store does not check for updates by itself.

## On a keypad phone

<p>
<img src="docs/keypad-home.png" width="32%" alt="The first page on a small keypad phone">
<img src="docs/keypad-list.png" width="32%" alt="A list of apps on a small keypad phone">
<img src="docs/keypad-app.png" width="32%" alt="An app's page on a small keypad phone">
</p>

| Key | What it does |
|---|---|
| 2 and 8 | Up and down |
| 4 and 6 | Change tab. On an app's page, 4 goes back |
| 5 or OK | Open or choose |
| 1 and 3 | Jump up or down |
| 0 | Check for updates |
| # | Search |
| * | Choose which apps to show |
| Menu | Settings |

## Questions

**Where do the apps come from?**
Each app is downloaded from the page where its own developer publishes it. A few apps with a free licence come from
[this repository](https://github.com/Vibe-coder-12/kosher-apps/releases/tag/free-apps), with their source code.
Before installing, the store checks that the file has its developer's signature.

**Are the apps checked?**
Every app that the store installs is scanned for viruses and spyware before it is added, and again every week.
Nobody has checked every zman, halacha or text in the apps. For halacha, ask your Rav.

**Are all the apps free, and without adverts?**
Not all. The store has no adverts, but some of the apps have adverts or ask for payment. Where this is known, the app's page says so.

**Why can't I install some of the apps?**
Most apps from Google Play can now be installed directly from the store. Some of these were re-packaged and may not work on every phone; for those, the store shows an option to get the original from Google Play. A few apps are still only available through Google Play itself.

**The store does not install on my phone.**
Some phones, such as several LG flip phones, only allow apps chosen by the maker of the phone or the network. The store cannot change that.

**How often is the list updated?**
The store looks for new versions of the apps every six hours. New apps are added after somebody has looked at them.

## Send in an app

**To put your own app in the store**, or suggest one that you know of:

1. Put the APK file on GitHub, under "Releases" of your app's page.
2. Fill in the [Suggest an app](https://github.com/Vibe-coder-12/kosher-apps/issues/new?template=app.yml) form (this needs a free GitHub account).

Within about ten minutes the file is checked by itself, also for viruses and spyware, and the answer comes under the form.
Once a week, somebody looks at the apps that passed. If the app suits a frum home, it goes into the store on everybody's phone.
Later versions come in by themselves: just put them on your page.

**Something is wrong**, or your app should be changed or taken out? Use the
[Report a problem](https://github.com/Vibe-coder-12/kosher-apps/issues/new?template=problem.yml) form.

## For programmers

| File or folder | What it is |
|---|---|
| `app/src/main/java/org/kosherapps/` | The store's code (Java, no libraries) |
| `app/src/main/assets/catalog.json` | The list that the store shows. Phones download it from here |
| `tools/apps.json` | The list of apps, written by hand |
| `tools/make_catalog.py` | Finds the newest versions, checks them and makes `catalog.json` |
| `tools/scan.py` | The safety scan |
| `tools/submit.py` | Checks the apps that people send in with the form |
| `tools/find.py` | Finds new apps on GitHub, for somebody to look at |
| `tools/play_download.py` | Downloads apps from Google Play and uploads them to the store |
| `tools/share_free.py`, `tools/free.txt` | Puts the apps with a free licence on the `free-apps` release |
| `.github/workflows/` | How GitHub builds the store and updates the list |
| `docs/` | The pictures on this page |
| `CLAUDE.md` | Technical notes |

## Copyright

Copyright (C) 2026 Vibe-coder-12. All rights reserved. You may download the finished store and use it for free for
personal use. The full terms are in [LICENSE](LICENSE), and what belongs to others is in [THIRD-PARTY.md](THIRD-PARTY.md).

Each app belongs to its developer. The developers have not approved or sponsored this store.
