# mKool — modifitseeritud eKool 7.6.8 klient

[English](README.md) · [Eesti](README.et.md)

Mitteametlik Androidi eKooli rakenduse modifikatsioon (`eu.ekool.app`,
versioon `7.6.8`) ja **mKool Lite** — kohalik veebiklient taastatud API-l.

Projekt ei ole seotud eKool OÜ-ga. Kasuta seda ainult oma kontoga.
Paigad ei möödu serveripoolsest tellimuse kontrollist (nt `402` hinnastatistika
või `467` täieliku päeviku/puudumiste puhul) — andmed sünteesitakse
vastustest, mille rakendus saab seaduslikult kätte.

## Võimalused

- **OLED-teema**: puhas must taust `#000000`, pinnad `#0C0C0C`,
  piirid `#1A1A1A`, tekst `#E7E9EC` ja pehmendatud aktsent `#4E9FE8`.
- **Päisebänner**: natiivne `PatchOverlay` kiht joonistab valitud pildi
  kõikide ekraanide ülaossa, välja arvatud `Konto` (põhivahelehed,
  ainelehed, vestlused ja sisemised lehed). Pealkirjad, tagasi-nupp,
  avatar ja seadete ikoon jäävad tööle; puudutused liiguvad edasi
  natiivsetele juhtelementidele. Pilt laetakse failist
  `work/decoded/assets/banner_test.jpg` (APK-s `assets/banner_test.jpg`)
  ja seda saab vahetada ilma koodi muutmata.
- **Natiivne Päevik lindist**: `/legacy/gradesheet`, `/consolidated` ja
  `/grades` vastused sünteesitakse päris lindist; ained, hinded ja
  hinde detailid avanevad rakenduse originaalekraanidel.
- **Puudumised**: `/legacy/absences90Days` ja `/lessonEventByAbsence`
  sünteesitakse puudumiste märgetest (`itemType: 6` lindis);
  `Päevik → Puudumised` kuvab kuupäevad, põhjuse ja autori.
- **Natiivne Tunniplaan**: väline Untise tunniplaan parsitakse kohaliku
  serveriga ja serveeritakse `/legacy/timetable/{role}/{start}/{end}` kaudu;
  `Kalender → Tunniplaan` kuvab tunnid natiivselt ilma kooli saidita.
- **Nädalaraport**: valge `weekly-reports.ekool.eu` asemel kuvatakse
  valitud nädala jaoks oma tume raport (hinded, kodutööd, tunniplaan,
  sündmused). See püütakse kinni APK WebView'is, seega töötab ka ilma
  puhverserverita.
- **Täiustatud natiivne Tunniplaan**: oma OLED-tunniplaanikiht nädalariba,
  valitavate päevapillide, ainete täisnimede, ühendatud paaristundide,
  paralleelrühmade, õpetaja/klassi siltide, "praegu/järgmine" oleku ja
  käsitsi värskendusega. Kuvatakse ainult `Kalender → Tunniplaan` all.
- **Natiivne hindekalkulaator**: Päevikus ainelehel ilmub nupp
  `Калькулятор`. See avab natiivse Androidi dialoogi aine hinnetega,
  trimesteri siht hindega, järelejäänud tööde arvuga ja vajalike hinnetega.
  Ilma brauseri ja veebileheta.
- **120 Hz**: rakenduse aken küsib ekraani suurimat toetatud
  värskendussagedust (`preferredRefreshRate`, `preferredDisplayModeId`,
  `View.setRequestedFrameRate`, `Window.setFrameRate`).
- **Sisseehitatud natiivsed API-paigad (ilma puhverserverita)**: APK-sisene
  OkHttp-vahelüli muudab `/legacy/person` (premium/rollilipud), sünteesib
  `gradesheet`/`grades` päris lindist, `absences90Days`/puudumiste detailid
  lindi märgetest, `timetable` otse kooli Untise lehelt ja nädalaraporti
  WebView lehe. Päevik, Puudumised, Tunniplaan ja Nädalaraport töötavad
  igas võrgus ilma MITM-i, USB ja arvutita.
- **Premium-lipud** on natiivselt paigatud; reklaamihostide blokeerimine
  jääb valikuliseks kohalikuks MITM-kihiks (`patches/addon.py`).
- **mKool Lite** (`client/`): sõltuvusteta kohalik veebiklient OAuth PKCE,
  lindipõhise päeviku ja arhiiviga, kalkulaator, Untise tunniplaan ja
  API-konsool.

## Struktuur

- `patches/` — modulaarne mitmproxy paigandussüsteem:
  - `patches/addon.py` — API vastuste paigad (`premium`, `journal_from_feed`,
    `timetable_native`, `weekly_report_analog`, `absences_from_notes`,
    `ads_block`);
  - `patches/config.json` — paiganduste lülitid ja seaded;
  - `patches/patchctl.sh` — käivitab/peatab mitmdumpi, `adb reverse` ja
    seadme puhverserveri;
  - `patches/android/PatchOverlay.java` — natiivne Androidi abiline:
    päisebänner kõikidel ekraanidel peale `Konto`, kalkulaatori nupp/dialoog
    ja kõrge värskendussageduse taotlus;
  - `patches/README.md` — paiganduste dokumentatsioon.
- `client/` — kohalik `mKool Lite` klient (Node.js, ilma sõltuvusteta).
- `scripts/` — korduvväärtustatav ehitus:
  - `scripts/patch_bundle.py` — OLED-paleti paigaldus Hermese bundle'isse;
  - `scripts/build_overlay.sh` — kompileerib `PatchOverlay.java` smaliks ja
    süstib selle `MainApplication.smali`-sse;
  - `scripts/rebuild_apk.sh` — ehitab APK uuesti ja allkirjastab;
  - `scripts/extract_paths.py` — abiskript bundle'i analüüsiks.
- `report/api.md` — täielik API/autentimise/andmemudelite kirjeldus ja
  ümiskirjutamise plaan.
- `report/endpoints.json`, `report/endpoints.txt` — masinloetav ja loetav
  otspunktide kataloog.
- `REPORT.md` — pöördprojekteerimise märkmed.
- `work/README.md` — ehituse ja allkirjastamise märkmed.

## Kiire algus

Rakenduse paigad (vajab USB kaudu ühendatud telefoni paigatud APK-ga,
mitmproxy kasutajasertifikaati ja mitmproxy't Pythoni keskkonnas):

```bash
./patches/patchctl.sh on
./patches/patchctl.sh status
./patches/patchctl.sh off
```

`on` käivitab ka väikese valvuri, mis taastab `adb reverse` tunnelid ja
seadme puhverserveri, kui USB ühendub uuesti või reverse-kaardistus kaob
(aitab vältida `ERR_PROXY_CONNECTION_FAILED` viga WebView'des).

Kohalik veebiklient:

```bash
cd client
node server.mjs
# http://127.0.0.1:8787
```

## APK ehitamine allikatest

Vaja on Android SDK build-tools'e (`d8`, `zipalign`, `apksigner`), `javac`,
`apktool.jar` ja originaalse eKool 7.6.8 APK-d, mis on lahti pakitud
`work/decoded` kausta (`apktool d`). Pane bänneripilt
`work/decoded/assets/banner_test.jpg`.

```bash
KEYSTORE=work/fork.keystore KEY_PASS=android KEY_ALIAS=fork \
  ./scripts/rebuild_apk.sh
```

Skript rakendab OLED-paleti, ehitab ja süstib `PatchOverlay`,
ehitab `work/decoded` uuesti, allkirjastab `work/signed/base.apk` ja
kontrollib allkirja. Split-APK-d allkirjastatakse sama võtmega.

## Märkused

- `client/.data/`, `patches/.state.json`, `work/*.keystore`, APK-failid ja
  originaalrakendusest eraldatud ressursid on `.gitignore`-s.
- Tokeneid ega paroole ei hoita hoidlas.
- Isiklik/hariduslik projekt; järgi eKooli kasutustingimusi.
