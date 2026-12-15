#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA_DIR="$ROOT/patches/android"
OUT_DIR="${OVERLAY_OUT:-/tmp/opencode/overlay_build}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ANDROID_JAR="${ANDROID_JAR:-$SDK/platforms/android-35/android.jar}"
D8="${D8:-$SDK/build-tools/35.0.0/d8}"
CMDLINE_LIB="${CMDLINE_LIB:-$(dirname "$(dirname "$SDK")")/cmdline-tools/latest/lib}"
if [ ! -d "$CMDLINE_LIB" ]; then CMDLINE_LIB="$(find "$HOME" -path '*/cmdline-tools/latest/lib' -type d 2>/dev/null | head -1)"; fi
DECODED="${DECODED:-$ROOT/work/decoded}"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR/classes" "$OUT_DIR/dex" "$OUT_DIR/smali"
mapfile -t JAVA_SRCS < <(find "$JAVA_DIR" -maxdepth 1 -name '*.java' | sort)
javac -source 8 -target 8 -Xlint:-options -cp "$ANDROID_JAR" -d "$OUT_DIR/classes" "${JAVA_SRCS[@]}"
mapfile -t CLASSES < <(find "$OUT_DIR/classes" -name '*.class')
"$D8" --min-api 24 --lib "$ANDROID_JAR" --output "$OUT_DIR/dex" "${CLASSES[@]}"
CP="$(find "$CMDLINE_LIB" -name '*.jar' | tr '\n' ':')"
java -cp "$CP" com.android.tools.smali.baksmali.Main d -o "$OUT_DIR/smali" "$OUT_DIR/dex/classes.dex"

TARGET_DIR="$DECODED/smali_classes3/eu/ekool/app"
mkdir -p "$TARGET_DIR"
rm -f "$TARGET_DIR"/PatchOverlay*.smali "$TARGET_DIR"/NativePatch*.smali "$TARGET_DIR"/TimetableNative*.smali "$TARGET_DIR"/WeeklyReportNative*.smali "$TARGET_DIR"/GradeNotifications*.smali
cp "$OUT_DIR"/smali/eu/ekool/app/PatchOverlay*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/NativePatch*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/TimetableNative*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/WeeklyReportNative*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/GradeNotifications*.smali "$TARGET_DIR/"

python3 - "$DECODED/smali_classes3/eu/ekool/app/MainApplication.smali" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
text = path.read_text()
call = "    invoke-static {p0}, Leu/ekool/app/PatchOverlay;->install(Landroid/app/Application;)V"
if call not in text:
    old = "    invoke-direct {p0}, Leu/ekool/app/MainApplication;->scheduleIntercomInit()V\n"
    new = old + "\n" + call + "\n"
    if old not in text:
        raise SystemExit("scheduleIntercomInit call not found in MainApplication.smali")
    text = text.replace(old, new, 1)
    path.write_text(text)
    print("patched MainApplication.smali")
else:
    print("MainApplication.smali already patched")
PY

python3 - "$DECODED/smali_classes3/com/reactnativecommunity/webview/RNCWebViewClient.smali" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
text = path.read_text()
if "interceptWebRequest" in text:
    print("RNCWebViewClient.smali already patched")
else:
    methods = """

.method public shouldInterceptRequest(Landroid/webkit/WebView;Landroid/webkit/WebResourceRequest;)Landroid/webkit/WebResourceResponse;
    .locals 2
    invoke-static {p1, p2}, Leu/ekool/app/NativePatch;->interceptWebRequest(Landroid/webkit/WebView;Landroid/webkit/WebResourceRequest;)Landroid/webkit/WebResourceResponse;
    move-result-object v0
    return-object v0
.end method

.method public shouldInterceptRequest(Landroid/webkit/WebView;Ljava/lang/String;)Landroid/webkit/WebResourceResponse;
    .locals 2
    invoke-static {p1, p2}, Leu/ekool/app/NativePatch;->interceptWebRequest(Landroid/webkit/WebView;Ljava/lang/String;)Landroid/webkit/WebResourceResponse;
    move-result-object v0
    return-object v0
.end method
"""
    path.write_text(text.rstrip() + methods)
    print("patched RNCWebViewClient.smali")
PY
python3 - "$DECODED/smali_classes3/com/google/firebase/messaging/FirebaseMessagingService.smali" <<'ENDPY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
text = path.read_text()
call = "    invoke-static {p0, p1}, Leu/ekool/app/GradeNotifications;->enhance(Landroid/content/Context;Landroid/content/Intent;)V"
if call not in text:
    marker = ".method public handleIntent(Landroid/content/Intent;)V\n    .locals 10\n"
    if marker not in text:
        raise SystemExit("handleIntent marker not found")
    text = text.replace(marker, marker + "\n" + call + "\n", 1)
    path.write_text(text)
    print("patched FirebaseMessagingService.smali")
else:
    print("FirebaseMessagingService.smali already patched")
ENDPY

python3 - "$DECODED/AndroidManifest.xml" "$DECODED/smali_classes4/io/invertase/googlemobileads/ReactNativeGoogleMobileAdsModule.smali" <<'ENDPY'
from pathlib import Path
import re
import sys
manifest = Path(sys.argv[1])
text = manifest.read_text()
if "MobileAdsInitProvider" in text:
    text = re.sub(r'\n?\s*<provider[^>]*MobileAdsInitProvider[^>]*/>', '', text)
    if "MobileAdsInitProvider" in text:
        text = re.sub(r'\n?\s*<provider[^>]*MobileAdsInitProvider.*?</provider>', '', text, flags=re.S)
    manifest.write_text(text)
    print("removed MobileAdsInitProvider from AndroidManifest.xml")

module = Path(sys.argv[2])
text = module.read_text()
if "disableAdsNoOp" not in text:
    init_method = """.method public final initialize(Lcom/facebook/react/bridge/Promise;)V
    .locals 1
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation

    # disableAdsNoOp
    const/4 v0, 0x0
    invoke-interface {p1, v0}, Lcom/facebook/react/bridge/Promise;->resolve(Ljava/lang/Object;)V
    return-void
.end method"""
    req_method = """.method public final setRequestConfiguration(Lcom/facebook/react/bridge/ReadableMap;Lcom/facebook/react/bridge/Promise;)V
    .locals 1
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation

    # disableAdsNoOp
    const/4 v0, 0x0
    invoke-interface {p2, v0}, Lcom/facebook/react/bridge/Promise;->resolve(Ljava/lang/Object;)V
    return-void
.end method"""
    for name, replacement in (("initialize", init_method), ("setRequestConfiguration", req_method)):
        pattern = re.compile(r"\.method public final " + name + r"\([^)]*\)V\n.*?\.end method", re.S)
        if not pattern.search(text):
            raise SystemExit("method not found: " + name)
        text = pattern.sub(lambda m, r=replacement: r, text, count=1)
    module.write_text(text)
    print("patched ReactNativeGoogleMobileAdsModule.smali")
else:
    print("ReactNativeGoogleMobileAdsModule.smali already patched")
ENDPY

python3 - "$DECODED/smali_classes4/io/invertase/googlemobileads" <<'ENDPY'
from pathlib import Path
import re
import sys
base = Path(sys.argv[1])
specs = [
    ("ReactNativeGoogleMobileAdsBannerAdViewManager.smali",
     r"\.method private requestAd\(Lio/invertase/googlemobileads/common/ReactNativeAdView;\)V\n.*?\.end method",
     """.method private requestAd(Lio/invertase/googlemobileads/common/ReactNativeAdView;)V
    .locals 0
    return-void
.end method"""),
    ("ReactNativeGoogleMobileAdsAppOpenModule.smali",
     r"\.method public final appOpenLoad\(I[^)]*\)V\n.*?\.end method",
     """.method public final appOpenLoad(ILjava/lang/String;Lcom/facebook/react/bridge/ReadableMap;)V
    .locals 0
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation
    return-void
.end method"""),
    ("ReactNativeGoogleMobileAdsInterstitialModule.smali",
     r"\.method public final interstitialLoad\(I[^)]*\)V\n.*?\.end method",
     """.method public final interstitialLoad(ILjava/lang/String;Lcom/facebook/react/bridge/ReadableMap;)V
    .locals 0
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation
    return-void
.end method"""),
    ("ReactNativeGoogleMobileAdsRewardedModule.smali",
     r"\.method public final rewardedLoad\(I[^)]*\)V\n.*?\.end method",
     """.method public final rewardedLoad(ILjava/lang/String;Lcom/facebook/react/bridge/ReadableMap;)V
    .locals 0
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation
    return-void
.end method"""),
    ("ReactNativeGoogleMobileAdsRewardedInterstitialModule.smali",
     r"\.method public final rewardedInterstitialLoad\(I[^)]*\)V\n.*?\.end method",
     """.method public final rewardedInterstitialLoad(ILjava/lang/String;Lcom/facebook/react/bridge/ReadableMap;)V
    .locals 0
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation
    return-void
.end method"""),
    ("ReactNativeGoogleMobileAdsNativeModule.smali",
     r"\.method public load\(Ljava/lang/String;Lcom/facebook/react/bridge/ReadableMap;Lcom/facebook/react/bridge/Promise;\)V\n.*?\.end method",
     """.method public load(Ljava/lang/String;Lcom/facebook/react/bridge/ReadableMap;Lcom/facebook/react/bridge/Promise;)V
    .locals 1
    .annotation runtime Lcom/facebook/react/bridge/ReactMethod;
    .end annotation
    const/4 v0, 0x0
    invoke-interface {p3, v0}, Lcom/facebook/react/bridge/Promise;->resolve(Ljava/lang/Object;)V
    return-void
.end method"""),
]
for filename, pattern, replacement in specs:
    path = base / filename
    text = path.read_text()
    if "disableAdsNoOp" in text:
        continue
    regex = re.compile(pattern, re.S)
    if not regex.search(text):
        raise SystemExit("ads method not found in " + filename)
    text = regex.sub(lambda m, r=replacement: r.replace(".locals", "# disableAdsNoOp\n    .locals", 1), text, count=1)
    path.write_text(text)
    print("patched ads " + filename)
ENDPY

echo "native patch smali installed into $TARGET_DIR"
