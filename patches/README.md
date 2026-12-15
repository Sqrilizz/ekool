# eKool 7.6.8 patch system

Patched APK + local mitmproxy server with modular patches.
Managed by `patches/patchctl.sh`.

## Enable / disable

```bash
./patches/patchctl.sh on      # mitmdump + adb reverse 8080/8787 + device proxy
./patches/patchctl.sh off     # restore normal phone networking
./patches/patchctl.sh status  # status, config, log tail
./patches/patchctl.sh list    # current config.json
```

The phone already trusts the user CA from `/tmp/opencode/mitm-conf`
(copy: `patches/mitmproxy-ca-cert.cer`), and the APK is patched with
`debuggable=true` and user CA trust.

`patchctl.sh` starts mitmdump, runs `adb reverse tcp:8080 tcp:8080` and
`adb reverse tcp:8787 tcp:8787`, then sets global `http_proxy=127.0.0.1:8080`.
A background watchdog re-checks the tunnel and proxy every 2 seconds while
patches are enabled, restoring them after USB/network reconnects. `status`
shows whether the watchdog is running.

## Patches (`patches/config.json`)

The file is re-read on every request — no restart needed.
Change values with `./patches/patchctl.sh set <key> <value>` or edit manually.

| Key | Effect |
|---|---|
| `premium` | Sets `roles[].mKoolActivated=true`, `premium=true`, `adData.hasPremium=["true"]` in `POST /legacy/person`. Removes client-side paywalls. |
| `ads_block` | Returns `204` for ad/mediation hosts (doubleclick, googlesyndication, admob, applovin, mediation.goog, etc.). |
| `journal_from_feed` | Synthesises `POST /legacy/gradesheet/{role}`, `/gradesheet/{role}/consolidated/{journalId}` and `/grades/{role}/{gradeId}` from the real `/legacy/feed/{role}`. Native **Päevik** shows subjects, grades and grade details. |
| `absences_from_notes` | Synthesises `POST /legacy/absences90Days/{role}` and `/lessonEventByAbsence/{role}/{id}` from absence notes (`itemType: 6` in the feed). Native **Päevik → Puudumised** shows dates, reason and author. |
| `timetable_native` | Synthesises `POST /legacy/timetable/{role}/{start}/{end}` from the parsed Untis schedule as `{eventList, weekNo}` (lesson number, time, subject, teacher, room). Native **Kalender → Tunniplaan** works without the external site. |
| `timetable_redirect` | Replaces `roles[].timetableUrl` with the local `http://127.0.0.1:8787/tt.html?...` page, which parses the external Untis timetable (class from `timetable_class`). Fallback when the week has no events. |
| `timetable_base` | Local client base URL (default `http://127.0.0.1:8787`). |
| `timetable_class` | Class used for the external timetable (currently `9B`). |
| `weekly_report_analog` | Replaces `weekly-reports.ekool.eu/weekly-report*` with a custom OLED report: weekly grades, homework from `/todolist`, Untis timetable by day and feed events. Opens in the stock WebView when tapping "nädalaraport". |
| `app_version` | Version sent in `/legacy/feed` requests (`7.6.8`). |

Patch log: `/tmp/opencode/mkool-patches.log`,
mitmdump log: `/tmp/opencode/mkool-patches-mitm.log`.

## Native layer in the APK

`patches/android/PatchOverlay.java`, `NativePatch.java`,
`TimetableNative.java` and `WeeklyReportNative.java` are compiled to smali
by `scripts/build_overlay.sh` and loaded from `MainApplication.onCreate`.
`NativePatch` registers an OkHttp factory/interceptor via reflection, so
premium flags, Päevik grades, Puudumised, the Untis timetable and the
weekly-report analogue work inside the APK without mitmproxy, `adb reverse`
or the local Node server. `scripts/build_overlay.sh` also injects
`shouldInterceptRequest` into `RNCWebViewClient` to serve the dark weekly
report from `WeeklyReportNative`. The mitmproxy addon remains as an optional
layer for ad-host blocking and development/fallback.

`PatchOverlay` itself is injected into `MainApplication.onCreate`.
It provides:

- header banner on every app screen except the `Konto` tab (68dp compact
  header on main tabs, 76dp with a back button on inner pages; touches on
  avatar, settings icon and title pass through to the native controls);
- floating `Калькулятор` button and native grade calculator dialog on the
  subject screen;
- custom native timetable overlay on `Kalender → Tunniplaan`: week strip,
  day pills, full subject names, merged double lessons, parallel groups,
  room chips, now/next status, refresh and on-device JSON cache fallback;
- layout-change-driven refresh (light 1.2 s fallback poll instead of heavy
  700 ms polling) and a reload button in the weekly-report banner;
- max refresh-rate request (120 Hz).

The banner image lives at `work/decoded/assets/banner_test.jpg` and is
packaged as `assets/banner_test.jpg`.

## Other apps

mitmproxy runs with `--allow-hosts`: TLS interception is limited to
`*.ekool.eu` and ad hosts. Other phone traffic is tunnelled without
certificate interception. Blocked ad hosts also fail to load in other apps.

## Dependencies

mitmproxy is installed in `/tmp/opencode/mitm-venv`. If it disappears:

```bash
python3 -m venv /tmp/opencode/mitm-venv
/tmp/opencode/mitm-venv/bin/pip install mitmproxy
```

The local client server on port 8787 (`client/server.mjs`) is needed for
`tt.html` and the web client; `patchctl.sh on` starts it automatically.
