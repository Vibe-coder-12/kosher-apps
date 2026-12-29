# Kosher Apps

An Android store of heimish apps, and apps made to suit a frum home: siddurim, zmanim, shiurim, kashrus,
news, music, keyboards, maps and tools. No adverts, no links and no browser.

## Download

[KosherApps.apk](https://github.com/Vibe-coder-12/kosher-apps/releases/download/apk-latest/KosherApps.apk) (Android 5 or newer)

To install, open the download link on the phone and open the file. Android may ask to allow installing
from the browser, and later to allow Kosher Apps to install apps.

## What it does

- **Sections and search**, in English and Hebrew, also with other spellings.
- **Choose apps:** show only apps that were made for your phone, work with a keypad, fit your phone, don't use the internet, are small, or are only in Google Play.
- **Details of each app:** version, size, what it can ask to use, and whether it fits your phone. "More details"
  has what the app does, what is new in it and where it comes from.
- **New:** a list of the apps that came into the store lately.
- **Safety scan:** every app's file is scanned before it comes into the list, and again every week: for viruses (ClamAV),
  spying apps (Echap's list) and addresses of bad websites. The app's page shows the day, and also whether there is code for adverts or for
  counting its use in it. An app in which something harmful is found is taken out, and the store tells whoever has it.
- **Similar apps:** a siddur's page leads to the other siddurim, a zmanim app's to the other zmanim apps, and so on.
- **Who made it** is on every app, with whose work it is built on, and there is a list of all the developers.
- **Install, open and remove.** The file comes straight from the page or website where the app's maker publishes it,
  or, for a few apps with a free licence, from the [free-apps](https://github.com/Vibe-coder-12/kosher-apps/releases/tag/free-apps)
  release here. It is installed only if it has the signature written in the list.
- **Updates:** one tap for all, a notification, or by itself on Android 12 and newer where Android allows
  it. Nothing is done by itself on Shabbos or Yom Tov.
- **New apps** on GitHub are looked for every day, and added after somebody has looked at them. Developers: give your
  repository the topic `kosher-apps`, or fill in the "Suggest an app" form under Issues.
- **Google Play:** apps that only Google Play has are opened there. On a phone without Google Play they have a section of their own.
- **Keypad phones:** 2/8 move, 4/6 change tab (4 goes back from an app's page), OK or 5 opens, 1/3 jump, 0 looks for newer versions,
  # searches, Menu opens the settings.

Nobody has checked every zman, halacha or text in the apps.

**Makers:** to have your app added, changed or taken out, please open an issue on this repository.

## What is in this repository

| File or folder | What it is |
|---|---|
| `tools/apps.json` | The list of apps, written by hand |
| `tools/make_catalog.py` | Looks up the newest versions, checks them and makes `catalog.json` |
| `tools/share_free.py`, `tools/free.txt` | Passes on apps whose free licence allows it, with their source code |
| `tools/scan.py` | The safety scan |
| `tools/look.py`, `tools/look.txt` | Looks at makers' pages for apps that could be added |
| `app/src/main/assets/catalog.json` | The list the store shows; the phones download it from here |
| `app/src/main/java/org/kosherapps/` | The store's code (Java) |
| `.github/workflows/` | How GitHub builds the APK, and updates the list every six hours |
| `CLAUDE.md` | Technical notes |
| `LICENSE`, `THIRD-PARTY.md` | The licence, and what belongs to others |

## Copyright

Copyright (C) 2026 Vibe-coder-12. All rights reserved. You may download the finished store and run it for
personal use. The full terms are in [LICENSE](LICENSE). The apps in the list belong to their makers.
