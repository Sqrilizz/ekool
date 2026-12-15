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
rm -f "$TARGET_DIR"/PatchOverlay*.smali "$TARGET_DIR"/NativePatch*.smali "$TARGET_DIR"/TimetableNative*.smali "$TARGET_DIR"/WeeklyReportNative*.smali
cp "$OUT_DIR"/smali/eu/ekool/app/PatchOverlay*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/NativePatch*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/TimetableNative*.smali "$TARGET_DIR/"
cp "$OUT_DIR"/smali/eu/ekool/app/WeeklyReportNative*.smali "$TARGET_DIR/"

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
echo "native patch smali installed into $TARGET_DIR"
