# Third-party parts

Kosher Apps has no code libraries inside. The notice in `LICENSE` does not apply to these:

| Part | Where it is used | Whose it is |
|---|---|---|
| Names and small icons of the apps in the list | `app/src/main/assets/catalog.json`, so that people can recognise the apps | Each app's maker |
| The apps themselves | Not in this repository: the store downloads each one from its maker's own page, or from the `free-apps` release | Each app's maker, under the maker's own licence |
| Apps on the `free-apps` release | Not in the store itself: passed on unchanged, with their source code | Each app's maker, under its own free licence (Halachic Times: GPL-3.0) |
| Rubik font, cut down to Latin and Hebrew letters | `app/src/main/assets/fonts/` | The Rubik Project Authors, SIL Open Font License 1.1 (`OFL.txt` beside it) |
| ClamAV and its signatures; the stalkerware-indicators list | Not in this repository or the store: fetched by GitHub for the safety scan of the apps (`tools/scan.py`) | Cisco Talos (GPL-2.0); Echap (CC-BY 4.0) |
| ISRG Root X1 and X2 certificates | `app/src/main/res/raw/`, for secure connections on older phones | Internet Security Research Group (Let's Encrypt) |

The makers have not made, approved or supported this store.
