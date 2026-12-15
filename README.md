# mKool — modified eKool 7.6.8 client

[English](README.md) · [Eesti](README.et.md)

An unofficial mod of the Android eKool app (`eu.ekool.app`, version `7.6.8`)
plus **mKool Lite**, a local web client built on the recovered API.

This project is not affiliated with eKool OÜ. Use it only with your own
account. Patches do not bypass server-side subscription checks (for example,
`402` on grade analytics or `467` on the full gradebook/absences) — data is
synthesised from responses the app can legitimately fetch.

## Features

- **OLED theme**: true black `#000000` background, `#0C0C0C` surfaces,
  `#1A1A1A` hairlines, `#E7E9EC` text and a softened `#4E9FE8` accent.
- **Header banner**: a native `PatchOverlay` layer draws a custom image
  across the top of every screen except `Konto` (main tabs, subject pages,
  chats and inner pages). Titles, back button, avatar and settings icon
  stay functional; touches pass through to the native controls.
  The image is loaded from `work/decoded/assets/banner_test.jpg`
  (`assets/banner_test.jpg` inside the APK) and can be swapped without
  changing code.
- **Native Päevik from the feed**: `/legacy/gradesheet`, `/consolidated`
  and `/grades` responses are synthesised from the real feed; subjects,
  grades and grade details open in the stock screens.
- **Puudumised (absences)**: `/legacy/absences90Days` and
  `/lessonEventByAbsence` are synthesised from absence notes
  (`itemType: 6` in the feed); `Päevik → Puudumised` shows dates, reason
  and author.
- **Native Tunniplaan**: the external Untis timetable is parsed by the
  local server and served through `/legacy/timetable/{role}/{start}/{end}`;
  `Kalender → Tunniplaan` lists lessons natively without the school site.
- **Nädalaraport (weekly report)**: instead of the white
  `weekly-reports.ekool.eu` placeholder, a custom dark report is rendered
  for the selected week (grades, homework, timetable, events). Intercepted
  natively in the APK WebView, so it works without a proxy too.
- **Improved native Tunniplaan**: a custom OLED timetable layer with a week
  strip, selectable day pills, full subject names, merged double lessons,
  parallel groups, teacher/room chips, "now/next" lesson status and manual
  refresh. Shows only in `Kalender → Tunniplaan`.
- **Native grade calculator**: a `Калькулятор` button appears on the
  subject screen in Päevik. It opens a native Android dialog prefilled with
  the subject's grades, target term grade, remaining assignments and
  required marks. No browser or web page involved.
- **120 Hz**: the app window requests the display's highest supported
  refresh rate (`preferredRefreshRate`, `preferredDisplayModeId`,
  `View.setRequestedFrameRate`, `Window.setFrameRate`).
- **Built-in native API patches (no proxy needed)**: an in-APK OkHttp
  interceptor patches `/legacy/person` (premium/role flags), synthesises
  `gradesheet`/`grades` from the real feed, `absences90Days`/absence
  details from feed notes, `timetable` directly from the school's
  Untis page and the weekly report WebView page. Päevik, Puudumised,
  Tunniplaan and Nädalaraport work on any network without MITM, USB or a PC.
- **Premium flags** are patched natively; optional ad-host blocking remains
  in the local MITM layer (`patches/addon.py`) when enabled.
- **mKool Lite** (`client/`): dependency-free local web client with OAuth
  PKCE, feed-based journal and archive, calculator, Untis timetable and an
  API console.

## Repository layout

- `patches/` — modular mitmproxy patch system:
  - `patches/addon.py` — API response patches (`premium`, `journal_from_feed`,
    `timetable_native`, `weekly_report_analog`, `absences_from_notes`,
    `ads_block`);
  - `patches/config.json` — patch toggles and settings;
  - `patches/patchctl.sh` — starts/stops mitmdump, `adb reverse` and the
    device proxy;
  - `patches/android/PatchOverlay.java` — native Android helper: header
    banner on every screen except `Konto`, calculator button/dialog and
    high refresh-rate request;
  - `patches/README.md` — patch documentation.
- `client/` — local `mKool Lite` client (Node.js, no dependencies).
- `scripts/` — reproducible build steps:
  - `scripts/patch_bundle.py` — applies the OLED palette to the Hermes bundle;
  - `scripts/build_overlay.sh` — compiles `PatchOverlay.java` to smali and
    injects it into `MainApplication.smali`;
  - `scripts/rebuild_apk.sh` — rebuilds and signs the APK;
  - `scripts/extract_paths.py` — helper for bundle analysis.
- `report/api.md` — full API/auth/data-model reference and rewrite blueprint.
- `report/endpoints.json`, `report/endpoints.txt` — machine- and human-readable
  endpoint catalogues.
- `REPORT.md` — reverse-engineering notes.
- `work/README.md` — build and signing notes.

## Quick start

App patches (requires a USB-connected phone with the patched APK, the
mitmproxy user CA installed and mitmproxy available in the Python env):

```bash
./patches/patchctl.sh on
./patches/patchctl.sh status
./patches/patchctl.sh off
```

`on` also starts a small watchdog that restores `adb reverse` tunnels and
the device proxy automatically if USB reconnects or the reverse mapping is
lost (avoids `ERR_PROXY_CONNECTION_FAILED` in WebViews).

Local web client:

```bash
cd client
node server.mjs
# http://127.0.0.1:8787
```

## Building the APK from sources

Requires Android SDK build-tools (`d8`, `zipalign`, `apksigner`), `javac`,
`apktool.jar` and the original eKool 7.6.8 APK decoded into `work/decoded`
(via `apktool d`). Put the banner image at
`work/decoded/assets/banner_test.jpg`.

```bash
KEYSTORE=work/fork.keystore KEY_PASS=android KEY_ALIAS=fork \
  ./scripts/rebuild_apk.sh
```

The script applies the OLED palette, builds and injects `PatchOverlay`,
rebuilds `work/decoded`, signs `work/signed/base.apk` and verifies the
signature. Split APKs are signed with the same key.

## Notes

- `client/.data/`, `patches/.state.json`, `work/*.keystore`, APK files and
  resources extracted from the original app are ignored in `.gitignore`.
- No tokens or passwords are stored in the repository.
- Personal/educational project; respect eKool's terms of service.
