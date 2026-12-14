# Patched eKool 7.6.8 build notes

## What is changed

`AndroidManifest.xml`:

- `android:debuggable="true"`;
- `android:networkSecurityConfig="@xml/network_security_config"`.

`res/xml/network_security_config.xml`:

```xml
<network-security-config>
    <base-config cleartextTrafficPermitted="true">
        <trust-anchors>
            <certificates src="system" />
            <certificates src="user" />
        </trust-anchors>
    </base-config>
</network-security-config>
```

This allows `adb`/`run-as` access on non-root devices and HTTPS
interception with a user CA (Android 7+). The Hermes bundle gets the OLED
palette via `scripts/patch_bundle.py`, and `PatchOverlay` (native header
banner, grade calculator, 120 Hz request) is injected into
`MainApplication.smali` by `scripts/build_overlay.sh`.

## Signing

Own key: `work/fork.keystore`, alias `fork`, password `android`
(not committed). Certificate: `CN=eKool FFFork, O=RE, C=EE`,
SHA-256 `b53b41214ae37bec22dd727344bee12fc7f30dc9957e4ac8e4a12e1abedc120f`.
All 4 APKs (base + 3 splits) are signed with v2/v3 schemes.

## Install

The original app is signed with eKool's key, so Android refuses an in-place
update (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Uninstall the original first
(app data will be lost; school data lives on the server):

```bash
adb install-multiple -r work/signed/base.apk \
  work/signed/split_config.arm64_v8a.apk \
  work/signed/split_config.ru.apk \
  work/signed/split_config.xxhdpi.apk
```

Alternatively change `applicationId` to `eu.ekool.app.fork` to install both
side by side (check the `ekool://auth` OAuth redirect for conflicts).

## Rebuild

Requires the original eKool 7.6.8 APK decoded into `work/decoded` and the
banner image at `work/decoded/assets/banner_test.jpg`.

```bash
KEYSTORE=work/fork.keystore KEY_PASS=android KEY_ALIAS=fork \
  ./scripts/rebuild_apk.sh
```

This runs the OLED bundle patch, compiles/injects `PatchOverlay`, rebuilds
with apktool and signs `work/signed/base.apk`. Split APKs are re-signed with
the same key (remove old `META-INF/*.SF/*.RSA/*.DSA/MANIFEST.MF`, run
zipalign + apksigner).

## Verify

```bash
apksigner verify --verbose --print-certs work/signed/base.apk
aapt2 dump xmltree --file AndroidManifest.xml work/signed/base.apk \
  | grep -E 'debuggable|networkSecurityConfig'
```

Expected: `debuggable=true`, `networkSecurityConfig=@xml/network_security_config`,
signature `CN=eKool FFFork`.

## Premium and patches

Premium status comes from `roles[].mKoolActivated` in
`POST https://api-v2.ekool.eu/legacy/person`; the client copies it to
`appStore.premiumActivated`. The modular mitmproxy addon in
`patches/addon.py` flips that flag, blocks ads and synthesises native
journal/absences/timetable/weekly-report responses. See `patches/README.md`
for configuration and usage.
