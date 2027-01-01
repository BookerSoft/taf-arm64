#!/bin/bash
# Builds a self-contained "TA Forever.app" for Apple Silicon (arm64, default on an arm64 Mac) or Intel (x86_64) Macs:
#   - the TAF client built with -PjavafxPlatform=mac-aarch64 or mac (JavaFX natives for that CPU)
#   - a Temurin JRE for that CPU (from the Adoptium API, SHA-256 checked)
#   - wine, which runs the Windows helpers (faf-uid.exe, gpgnet4ta.exe, maptool.exe, talauncher.exe) and
#     TotalA.exe, x86_64 under Rosetta 2. Default (--wine cx): the FOSS CrossOver wine with DXMT built by
#     tools/build-cx-wine.sh (its install dir: --cx-wine-dir), so cnc-ddraw's Direct3D 11 renderer reaches Metal.
#     --wine gcenx: the latest Gcenx wine-staging build (github.com/Gcenx/macOS_Wine_builds) instead.
#
# Usage (from the repository root, on macOS):
#   packaging/macos/make-app.sh [--version 2026.12.1] [--arch arm64|x86_64] [--jre 21] [--out build/macos] [--skip-build]
#                               [--wine cx|gcenx] [--cx-wine-dir /Volumes/untitled/wine-build/install]
#                               [--native-launch-dir DIR]   (folder with native talauncher, gpgnet4ta and maptool)
#                               [--native-client]   ("TA Forever Native.app": its own settings, logs and cache in ~/.taforever-native)
#
# Building needs a JDK 19 or 20 (the Gradle 8.3 wrapper does not run on 21+). Set BUILD_JAVA_HOME, or the
# script asks /usr/libexec/java_home for 20, then 19. The bundled runtime (--jre) can be newer; default 21 LTS.
# Set GITHUB_TOKEN to avoid GitHub API rate limits.
set -euo pipefail

VERSION="unspecified"
JRE_FEATURE="21"
OUT="build/macos"
SKIP_BUILD=false
WINE_KIND="cx"
CX_WINE_DIR="/Volumes/untitled/wine-build/install"
NATIVE_LAUNCH_DIR=""
ARCH="$(uname -m)"
APP_NAME="TA Forever"
BUNDLE_ID="com.taforever.client"
DATA_FOLDER=".taforever"

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --jre) JRE_FEATURE="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=true; shift ;;
    --wine) WINE_KIND="$2"; shift 2 ;;
    --arch) ARCH="$2"; shift 2 ;;
    --cx-wine-dir) CX_WINE_DIR="$2"; shift 2 ;;
    --native-launch-dir) NATIVE_LAUNCH_DIR="$2"; shift 2 ;;
    --native-client) APP_NAME="TA Forever Native"; BUNDLE_ID="com.taforever.client.native"; DATA_FOLDER=".taforever-native"; shift ;;
    -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

[ "$(uname -s)" = "Darwin" ] || { echo "Run this on macOS." >&2; exit 1; }
[ -f build.gradle ] || { echo "Run this from the repository root." >&2; exit 1; }

case "$ARCH" in
  arm64|aarch64) ARCH=arm64; JAVAFX_PLATFORM=mac-aarch64; JRE_ARCH=aarch64 ;;
  x86_64|x64|intel) ARCH=x86_64; JAVAFX_PLATFORM=mac; JRE_ARCH=x64 ;;
  *) echo "Unknown --arch $ARCH (arm64 or x86_64)" >&2; exit 2 ;;
esac
echo "==> Building for $ARCH (JavaFX $JAVAFX_PLATFORM, JRE $JRE_ARCH)"

REPO="$(pwd)"
WORK="$REPO/$OUT/work"
APP="$REPO/$OUT/$APP_NAME.app"
mkdir -p "$WORK"

# JSON helper: macOS always has JavaScript for Automation, so no python/jq needed.
# Usage: json_eval <file> '<JS expression over the parsed value "j">'
json_eval() {
  osascript -l JavaScript -e "
    ObjC.import('Foundation');
    var s = $.NSString.stringWithContentsOfFileEncodingError('$1', $.NSUTF8StringEncoding, null).js;
    var j = JSON.parse(s);
    var r = ($2);
    r === undefined || r === null ? '' : String(r);"
}

curl_gh() {
  if [ -n "${GITHUB_TOKEN:-}" ]; then
    curl -fsSL -H "Authorization: Bearer $GITHUB_TOKEN" -H "Accept: application/vnd.github+json" "$@"
  else
    curl -fsSL -H "Accept: application/vnd.github+json" "$@"
  fi
}

check_sha256() { # <file> <expected hex>
  local got
  got="$(shasum -a 256 "$1" | awk '{print $1}')"
  if [ "$got" != "$2" ]; then
    echo "SHA-256 mismatch for $1: expected $2, got $got" >&2
    exit 1
  fi
}

[ "$DATA_FOLDER" = ".taforever" ] || [ -n "$NATIVE_LAUNCH_DIR" ] || { echo "--native-client needs --native-launch-dir: without the native talauncher, gpgnet4ta and maptool no lobby game can start ta-native." >&2; exit 2; }

# ---------------------------------------------------------------- 1. client
if [ "$SKIP_BUILD" = false ]; then
  if [ -z "${BUILD_JAVA_HOME:-}" ]; then
    BUILD_JAVA_HOME="$(/usr/libexec/java_home -v 20 2>/dev/null || /usr/libexec/java_home -v 19 2>/dev/null || true)"
  fi
  [ -n "$BUILD_JAVA_HOME" ] || { echo "Need a JDK 19/20 to build; set BUILD_JAVA_HOME." >&2; exit 1; }
  echo "==> Building client with $BUILD_JAVA_HOME"
  JAVA_HOME="$BUILD_JAVA_HOME" ./gradlew -Pversion="$VERSION" -PjavafxPlatform="$JAVAFX_PLATFORM" installDist --no-daemon
fi
DIST="$REPO/build/install/downlords-faf-client"
NATIVE="$REPO/build/resources/native"
[ -d "$DIST" ] && [ -d "$NATIVE" ] || { echo "No build output in $DIST / $NATIVE." >&2; exit 1; }
# installDist puts the jars either directly in $DIST or in $DIST/lib
if [ -d "$DIST/lib" ]; then JARS="$DIST/lib"; else JARS="$DIST"; fi
ls "$JARS"/javafx-graphics-*-"$JAVAFX_PLATFORM".jar >/dev/null 2>&1 || {
  echo "The build is not $JAVAFX_PLATFORM (no javafx-graphics-*-$JAVAFX_PLATFORM.jar). Rebuild without --skip-build." >&2; exit 1; }

# ---------------------------------------------------------------- 2. JRE
echo "==> Temurin $JRE_FEATURE JRE (mac/$JRE_ARCH)"
curl -fsSL "https://api.adoptium.net/v3/assets/latest/$JRE_FEATURE/hotspot?architecture=$JRE_ARCH&image_type=jre&os=mac&vendor=eclipse" \
  -o "$WORK/jre.json"
JRE_URL="$(json_eval "$WORK/jre.json" "j.filter(function(a){return a.binary.package.name.match(/\\.tar\\.gz\$/)})[0].binary.package.link")"
JRE_SHA="$(json_eval "$WORK/jre.json" "j.filter(function(a){return a.binary.package.name.match(/\\.tar\\.gz\$/)})[0].binary.package.checksum")"
JRE_NAME="$(json_eval "$WORK/jre.json" "j[0].release_name")"
[ -n "$JRE_URL" ] || { echo "No Temurin $JRE_FEATURE JRE for mac/$JRE_ARCH found." >&2; exit 1; }
if [ ! -f "$WORK/jre-$JRE_NAME.tar.gz" ]; then
  curl -fL --retry 3 -o "$WORK/jre-$JRE_NAME.tar.gz" "$JRE_URL"
fi
check_sha256 "$WORK/jre-$JRE_NAME.tar.gz" "$JRE_SHA"
echo "    $JRE_NAME"

# ---------------------------------------------------------------- 3. wine
if [ "$WINE_KIND" = cx ]; then
  echo "==> CrossOver (FOSS) wine + DXMT from $CX_WINE_DIR"
  [ -x "$CX_WINE_DIR/bin/wine" ] || { echo "No wine build at $CX_WINE_DIR (run tools/build-cx-wine.sh, or use --wine gcenx)." >&2; exit 1; }
  grep -q -a macdrv_functions "$CX_WINE_DIR/lib/wine/x86_64-unix/winemac.so" \
    || { echo "$CX_WINE_DIR's winemac.so lacks macdrv_functions (DXMT could not present)." >&2; exit 1; }
  [ -f "$CX_WINE_DIR/lib/wine/i386-windows/winemetal.dll" ] || { echo "No DXMT in $CX_WINE_DIR." >&2; exit 1; }
  WINE_TAG="crossover-sources-26.3.0 ($("$CX_WINE_DIR/bin/wine" --version 2>/dev/null || echo "wine 11")) + DXMT v0.80"
  echo "    $WINE_TAG"
else
echo "==> Latest Gcenx wine-staging"
curl_gh "https://api.github.com/repos/Gcenx/macOS_Wine_builds/releases/latest" -o "$WORK/wine.json"
WINE_FILTER="(j.assets.filter(function(a){return /^wine-staging-.*-(osx64|macos-x64)\\.tar\\.xz\$/.test(a.name)})[0] || {})"
WINE_ASSET="$(json_eval "$WORK/wine.json" "$WINE_FILTER.name")"
WINE_URL="$(json_eval "$WORK/wine.json" "$WINE_FILTER.browser_download_url")"
WINE_DIGEST="$(json_eval "$WORK/wine.json" "$WINE_FILTER.digest")"
WINE_TAG="$(json_eval "$WORK/wine.json" "j.tag_name")"
[ -n "$WINE_URL" ] || { echo "No wine-staging-*-osx64/macos-x64.tar.xz in the latest Gcenx release ($WINE_TAG)." >&2; exit 1; }
if [ ! -f "$WORK/$WINE_ASSET" ]; then
  curl -fL --retry 3 -o "$WORK/$WINE_ASSET" "$WINE_URL"
fi
case "$WINE_DIGEST" in
  sha256:*) check_sha256 "$WORK/$WINE_ASSET" "${WINE_DIGEST#sha256:}" ;;
  *) echo "    (GitHub published no digest for $WINE_ASSET; size $(stat -f %z "$WORK/$WINE_ASSET") bytes)" ;;
esac
echo "    $WINE_TAG / $WINE_ASSET"
fi

# ---------------------------------------------------------------- 3b. winetricks (+ cabextract)
# winetricks sets up the wine prefix (DirectPlay) on first run and from the client's Mod Test > Set up Wine.
# Pinned to a tagged release; the tarball's checksum is checked so a changed download is refused.
WINETRICKS_TAG="20260125"
WINETRICKS_SHA256="2890bd9fbbade4638e58b4999a237273192df03b58516ae7b8771e09c22d2f56"
echo "==> winetricks $WINETRICKS_TAG"
if [ ! -f "$WORK/winetricks-$WINETRICKS_TAG.tar.gz" ]; then
  curl -fL --retry 3 -o "$WORK/winetricks-$WINETRICKS_TAG.tar.gz" \
    "https://github.com/Winetricks/winetricks/archive/refs/tags/$WINETRICKS_TAG.tar.gz"
fi
check_sha256 "$WORK/winetricks-$WINETRICKS_TAG.tar.gz" "$WINETRICKS_SHA256"
# directplay (and other verbs) unpack .cab files with cabextract. Use the build machine's (e.g. Homebrew's) when it is
# built for $ARCH and only links system libraries, so the app does not need Homebrew. Otherwise (e.g. an Intel app built
# on Apple Silicon, whose Homebrew cabextract is arm64: "Bad CPU type in executable" on an Intel Mac) build one for $ARCH
# from the cabextract source release (checksum checked).
CABEXTRACT_VERSION="1.12"
CABEXTRACT_SHA256="8f39ad5f9c076b9c62c67dea4f8649e75dcc16899a2d8122ca32ba68262cb713"
CABEXTRACT="$(command -v cabextract || true)"
if [ -n "$CABEXTRACT" ]; then
  CABEXTRACT="$(cd "$(dirname "$CABEXTRACT")" && pwd -P)/$(basename "$CABEXTRACT")"
  CABEXTRACT="$(readlink -f "$CABEXTRACT" 2>/dev/null || echo "$CABEXTRACT")"
  if ! lipo -archs "$CABEXTRACT" 2>/dev/null | tr ' ' '\n' | grep -qx "$ARCH"; then
    echo "    ($CABEXTRACT is $(lipo -archs "$CABEXTRACT" 2>/dev/null), not $ARCH; building one)"
    CABEXTRACT=""
  elif otool -L "$CABEXTRACT" | tail -n +2 | grep -v -q -E '^\s*/usr/lib/|^\s*/System/'; then
    echo "    ($CABEXTRACT links non-system libraries; building one)"
    CABEXTRACT=""
  fi
fi
if [ -z "$CABEXTRACT" ]; then
  CAB_TGZ="$WORK/cabextract-$CABEXTRACT_VERSION.tar.gz"
  CAB_BUILD="$WORK/cabextract-$CABEXTRACT_VERSION-$ARCH"
  if [ ! -x "$CAB_BUILD/cabextract" ]; then
    [ -f "$CAB_TGZ" ] || curl -fL --retry 3 -o "$CAB_TGZ" "https://www.cabextract.org.uk/cabextract-$CABEXTRACT_VERSION.tar.gz"
    check_sha256 "$CAB_TGZ" "$CABEXTRACT_SHA256"
    rm -rf "$CAB_BUILD"; mkdir -p "$CAB_BUILD"
    tar -xzf "$CAB_TGZ" -C "$CAB_BUILD" --strip-components 1
    ( cd "$CAB_BUILD" && ./configure --host="$ARCH-apple-darwin" CC="clang -arch $ARCH -mmacosx-version-min=11.0" >/dev/null \
        && make -j"$(sysctl -n hw.ncpu)" >/dev/null ) || { echo "Building cabextract for $ARCH failed." >&2; exit 1; }
  fi
  CABEXTRACT="$CAB_BUILD/cabextract"
fi
lipo -archs "$CABEXTRACT" | tr ' ' '\n' | grep -qx "$ARCH" || { echo "$CABEXTRACT is not built for $ARCH." >&2; exit 1; }
echo "    cabextract: $CABEXTRACT ($(lipo -archs "$CABEXTRACT"))"

# ---------------------------------------------------------------- 4. assemble
echo "==> Assembling $APP"
rm -rf "$APP"
CONTENTS="$APP/Contents"
RES="$CONTENTS/Resources"
mkdir -p "$CONTENTS/MacOS" "$RES/app/lib" "$RES/app/natives" "$RES/jre" "$RES/wine"

cp "$JARS"/*.jar "$RES/app/lib/"
cp -R "$NATIVE/." "$RES/app/natives/"
# Linux ELF helpers are useless on macOS (only the .exe builds run, through wine)
for f in faf-uid natives/bin/gpgnet4ta natives/bin/maptool natives/bin/compare_assets natives/bin/testapp; do
  rm -f "$RES/app/natives/${f#natives/}"
done

# Optional: native talauncher, gpgnet4ta and maptool for players who choose ta-native as their game program (NativeGame.java).
# ta-native itself is made from the player's own TotalA.exe, so it never goes into the app.
if [ -n "$NATIVE_LAUNCH_DIR" ]; then
  mkdir -p "$RES/app/natives/bin/ta-native"
  for f in talauncher gpgnet4ta maptool; do
    [ -x "$NATIVE_LAUNCH_DIR/$f" ] || { echo "$NATIVE_LAUNCH_DIR/$f not found (--native-launch-dir)." >&2; exit 1; }
    lipo -archs "$NATIVE_LAUNCH_DIR/$f" | tr ' ' '\n' | grep -qx "$ARCH" || { echo "$NATIVE_LAUNCH_DIR/$f is not built for $ARCH." >&2; exit 1; }
  done
  # with the Qt they need, so that they run on Macs without Homebrew
  python3 "$REPO/packaging/macos/bundle-native-helpers.py" "$NATIVE_LAUNCH_DIR" "$RES/app/natives/bin/ta-native"
fi

tar -xzf "$WORK/jre-$JRE_NAME.tar.gz" -C "$RES/jre" --strip-components 1
[ -x "$RES/jre/Contents/Home/bin/java" ] || { echo "Unexpected JRE layout." >&2; exit 1; }

if [ "$WINE_KIND" = cx ]; then
  # Same layout as the Gcenx app bundle, so the launcher finds <x>.app/Contents/Resources/wine/bin/wine
  CXW="$RES/wine/Wine CX.app/Contents/Resources/wine"
  mkdir -p "$CXW"
  ditto "$CX_WINE_DIR" "$CXW"
  rm -rf "$CXW/include" "$CXW/share/man" "$CXW/lib/wine/"*"/"*.a 2>/dev/null || true
  # The build has -g debug info: strip it from the PE DLLs and unix libraries (several hundred MB)
  find "$CXW/lib/wine/i386-windows" -type f \( -name '*.dll' -o -name '*.exe' -o -name '*.drv' -o -name '*.sys' \) \
    -exec i686-w64-mingw32-strip --strip-debug {} + 2>/dev/null || true
  find "$CXW/lib/wine/x86_64-windows" -type f \( -name '*.dll' -o -name '*.exe' -o -name '*.drv' -o -name '*.sys' \) \
    -exec x86_64-w64-mingw32-strip --strip-debug {} + 2>/dev/null || true
  find "$CXW/lib" "$CXW/bin" -type f \( -name '*.so' -o -name '*.dylib' -o -perm -u+x \) -exec strip -S {} + 2>/dev/null || true
  touch "$RES/wine/CX"
  cat > "$RES/wine/Wine CX.app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>com.taforever.wine-cx</string>
<key>CFBundleName</key><string>Wine CX</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>CFBundleShortVersionString</key><string>26.3.0</string>
</dict></plist>
PLIST
  cp "$REPO/../tools/build-cx-wine.sh" "$RES/wine/" 2>/dev/null || true
  cat > "$RES/wine/README.txt" <<README
TA Forever's wine: CodeWeavers' FOSS CrossOver wine, source crossover-sources-26.3.0.tar.gz
(https://media.codeweavers.com/pub/crossover/source/), LGPL-2.1-or-later (see Wine CX.app/Contents/Resources/wine/share/wine
and https://www.winehq.org/license), built x86_64 (Rosetta 2) wow64 by build-cx-wine.sh in this folder,
with FreeType (FTL/GPL-2) from the same sources, and DXMT v0.80 (zlib licence, https://github.com/3Shain/dxmt)
added as builtin d3d11/dxgi/d3d10core/winemetal so Direct3D 11 runs on Metal.
README
else
  tar -xJf "$WORK/$WINE_ASSET" -C "$RES/wine"
fi
WINE_APP="$(cd "$RES/wine" && ls -d *.app | head -1)"
[ -x "$RES/wine/$WINE_APP/Contents/Resources/wine/bin/wine" ] || { echo "Unexpected wine layout in $RES/wine." >&2; exit 1; }
echo "$WINE_TAG ${WINE_ASSET:-}" > "$RES/wine/VERSION"

mkdir -p "$RES/winetricks"
tar -xzf "$WORK/winetricks-$WINETRICKS_TAG.tar.gz" -C "$RES/winetricks" --strip-components 2 \
  "winetricks-$WINETRICKS_TAG/src/winetricks"
tar -xzf "$WORK/winetricks-$WINETRICKS_TAG.tar.gz" -O "winetricks-$WINETRICKS_TAG/COPYING" > "$RES/winetricks/COPYING.winetricks"
chmod +x "$RES/winetricks/winetricks"
if [ -n "$CABEXTRACT" ]; then
  cp "$CABEXTRACT" "$RES/winetricks/cabextract"
  chmod +x "$RES/winetricks/cabextract"
fi
cat > "$RES/winetricks/README.txt" <<README
winetricks $WINETRICKS_TAG (LGPL-2.1+, https://github.com/Winetricks/winetricks, see COPYING.winetricks)
cabextract $( [ -n "$CABEXTRACT" ] && "$CABEXTRACT" --version 2>/dev/null | head -1 ) (GPL-3.0+, source: https://www.cabextract.org.uk/)
README

# ---------------------------------------------------------------- 4b. mac fixes (packaging/macos/mac-fixes)
# The fixes first made by hand on the Mac mini (~/.taforever/mac-fixes/reapply.sh), built into every app:
#  - bin/wine becomes wine-wrapper.sh (the real binary is wine.real): rewrites --gamepath on external volumes to the
#    prefix's drive letter, and starts the TA input helper beside gpgnet4ta.exe
#  - lib/wine/x86_64-unix/libfreetype.6.dylib -> ../../libfreetype.6.dylib, so wine finds FreeType without DYLD_*
#  - taf-input.exe (built here from taf-input.c with mingw): mouse buttons (middle, side buttons, side+click chords)
#    -> keys, and Cmd+P -> Pause; the launcher installs it into ~/.taforever/mac-fixes/pausekey with taf-input.ini
#  - taf-mousebuttons.jar in lib/: a "Mouse buttons…" button next to "Wine settings" that opens the helper's settings
FIXES="$REPO/packaging/macos/mac-fixes"
echo "==> Mac fixes (wine wrapper, FreeType link, mouse buttons helper)"
if [ "$WINE_KIND" = cx ]; then
  WB="$RES/wine/$WINE_APP/Contents/Resources/wine/bin"
  mv "$WB/wine" "$WB/wine.real"
  cp "$FIXES/wine-wrapper.sh" "$WB/wine"; chmod 755 "$WB/wine"
  ln -sfn ../../libfreetype.6.dylib "$RES/wine/$WINE_APP/Contents/Resources/wine/lib/wine/x86_64-unix/libfreetype.6.dylib"
fi
mkdir -p "$RES/mac-fixes/pausekey"
# TAF_INPUT_EXE: a taf-input.exe already built from taf-input.c (CI builds it once; it is a Windows program, so the
# same file serves both CPUs). Otherwise build it here.
if [ -n "${TAF_INPUT_EXE:-}" ] && [ -f "$TAF_INPUT_EXE" ]; then
  cp "$TAF_INPUT_EXE" "$RES/mac-fixes/pausekey/taf-input.exe"
else
  command -v i686-w64-mingw32-gcc >/dev/null || { echo "Need i686-w64-mingw32-gcc for taf-input.exe (brew install mingw-w64), or set TAF_INPUT_EXE." >&2; exit 1; }
  i686-w64-mingw32-gcc -O2 -s -Wall -mwindows -static -o "$RES/mac-fixes/pausekey/taf-input.exe" "$FIXES/taf-input.c" -lcomctl32
fi
cp "$FIXES/taf-input.ini" "$FIXES/taf-input.c" "$FIXES/list-mice.sh" "$RES/mac-fixes/pausekey/"
FIX_JDK="${BUILD_JAVA_HOME:-$(/usr/libexec/java_home -v 20 2>/dev/null || /usr/libexec/java_home -v 19 2>/dev/null || true)}"
[ -x "$FIX_JDK/bin/javac" ] || { echo "Need a JDK (BUILD_JAVA_HOME) to build taf-mousebuttons.jar." >&2; exit 1; }
rm -rf "$WORK/mousebuttons"; mkdir -p "$WORK/mousebuttons/classes/META-INF"
"$FIX_JDK/bin/javac" -nowarn --release 19 -cp "$RES/app/lib/*" -d "$WORK/mousebuttons/classes" "$FIXES/mousebuttons/taf/MouseButtonsAgent.java"
cp "$FIXES/mousebuttons/META-INF/spring.factories" "$WORK/mousebuttons/classes/META-INF/"
"$FIX_JDK/bin/jar" --create --file "$RES/app/lib/taf-mousebuttons.jar" -C "$WORK/mousebuttons/classes" .

# TA Mouse Remap.app: the native mouse-button remapper (mousemap/taf-mousemap.m), for buttons wine never sees.
# Universal (arm64 + x86_64), so it is the same in both apps; its own small app so macOS's Accessibility permission
# belongs to it. The launcher starts it when [native] enabled=1 in taf-input.ini.
MM_APP="$RES/mac-fixes/TA Mouse Remap.app"
mkdir -p "$MM_APP/Contents/MacOS"
clang -O2 -Wall -fobjc-arc -arch arm64 -arch x86_64 -mmacosx-version-min=11.0 \
  -framework AppKit -framework ApplicationServices -framework Carbon \
  -o "$MM_APP/Contents/MacOS/taf-mousemap" "$FIXES/mousemap/taf-mousemap.m"
cat > "$MM_APP/Contents/Info.plist" <<MMPLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>TA Mouse Remap</string>
  <key>CFBundleIdentifier</key><string>com.taforever.mousemap</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleExecutable</key><string>taf-mousemap</string>
  <key>LSUIElement</key><true/>
  <key>LSMinimumSystemVersion</key><string>11.0</string>
</dict>
</plist>
MMPLIST
codesign --force --sign - --identifier com.taforever.mousemap "$MM_APP" >/dev/null 2>&1 || true

# icon
ICONSET="$WORK/taf.iconset"
rm -rf "$ICONSET"; mkdir -p "$ICONSET"
SRC_ICON="$REPO/src/media/appicon/taf-logo-crystal-nodt-512.png"
for s in 16 32 128 256 512; do
  sips -z $s $s "$SRC_ICON" --out "$ICONSET/icon_${s}x${s}.png" >/dev/null
  d=$((s * 2)); [ $d -le 512 ] && sips -z $d $d "$SRC_ICON" --out "$ICONSET/icon_${s}x${s}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$RES/taf.icns"

cat > "$CONTENTS/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleName</key><string>$APP_NAME</string>
  <key>CFBundleDisplayName</key><string>$APP_NAME</string>
  <key>CFBundleIdentifier</key><string>$BUNDLE_ID</string>
  <key>CFBundleVersion</key><string>$VERSION</string>
  <key>CFBundleShortVersionString</key><string>$VERSION</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleExecutable</key><string>taf-client</string>
  <key>CFBundleIconFile</key><string>taf.icns</string>
  <key>LSMinimumSystemVersion</key><string>11.0</string>
  <key>LSArchitecturePriority</key><array><string>$ARCH</string></array>
  <key>NSHighResolutionCapable</key><true/>
</dict>
</plist>
PLIST

# The launcher. Same VM options as taf-java-client.vmoptions, but with the bundled JRE and wine.
cat > "$CONTENTS/MacOS/taf-client" <<'LAUNCHER'
#!/bin/bash
CONTENTS="$(cd "$(dirname "$0")/.." && pwd)"
RES="$CONTENTS/Resources"
# This app's name and its folder for settings, logs and cache (written by make-app.sh)
APP_NAME="@APP_NAME@"
DATA_DIR="$HOME/@DATA_FOLDER@"
LOG_DIR="$HOME/Library/Logs/TAForever"
[ "$DATA_DIR" = "$HOME/.taforever" ] || LOG_DIR="$DATA_DIR/logs"

# An app with its own folder starts with a copy of the settings of the regular client, once
if [ "$DATA_DIR" != "$HOME/.taforever" ] && [ ! -e "$DATA_DIR" ]; then
  mkdir -p "$DATA_DIR/mac-fixes/pausekey"; chmod 700 "$DATA_DIR"
  for f in client.prefs wine-default.conf wine-launch.properties mac-fixes/pausekey/taf-input.ini; do
    [ -f "$HOME/.taforever/$f" ] && cp -p "$HOME/.taforever/$f" "$DATA_DIR/$f"
  done
fi
mkdir -p "$LOG_DIR"
exec >>"$LOG_DIR/launcher.log" 2>&1
echo "=== $(date) starting $CONTENTS"
export TAF_DATA_DIR="$DATA_DIR"                                      # for bin/wine (wine-wrapper.sh)
export TA_INPUT_INI="$DATA_DIR/mac-fixes/pausekey/taf-input.ini"     # for ta-native

JAVA="$RES/jre/Contents/Home/bin/java"
WINE_APP="$(ls -d "$RES"/wine/*.app 2>/dev/null | head -1)"
WINE="$WINE_APP/Contents/Resources/wine/bin/wine"
# ~/.taforever/wine-default.conf (optional): TAF_WINE=/path/to/wine and WINEPREFIX=/path/to/prefix make another wine
# the default; values already set in the environment win. Delete the file to go back to the bundled wine.
WINE_DEFAULT_CONF="$DATA_DIR/wine-default.conf"
if [ -f "$WINE_DEFAULT_CONF" ]; then
  while IFS='=' read -r key value; do
    value="${value/#\~/$HOME}"
    case "$key" in
      TAF_WINE) [ -z "$TAF_WINE" ] && TAF_WINE="$value" ;;
      WINEPREFIX) [ -z "$WINEPREFIX" ] && export WINEPREFIX="$value" ;;
      DXMT_*) [ -z "${!key}" ] && export "$key=$value" ;;
    esac
  done < <(grep -E '^(TAF_WINE|WINEPREFIX|DXMT_[A-Z_]+)=' "$WINE_DEFAULT_CONF")
  echo "--- $WINE_DEFAULT_CONF: TAF_WINE=$TAF_WINE WINEPREFIX=$WINEPREFIX"
fi
# TAF_WINE: use another wine (e.g. a different Gcenx wine-staging) instead of the bundled one, for testing
if [ -n "$TAF_WINE" ] && [ -x "$TAF_WINE" ]; then
  echo "--- TAF_WINE: using $TAF_WINE instead of the bundled wine"
  WINE="$TAF_WINE"
fi

# The bundled CrossOver wine (+DXMT): its own FreeType, AVX advertised to Rosetta as CrossOver does, and its own prefix
# (~/.wine-taf was made by the newer Gcenx wine)
CX_DEFAULT_PREFIX=""
if [ -f "$RES/wine/CX" ] && [ "$WINE" = "$WINE_APP/Contents/Resources/wine/bin/wine" ]; then
  export DYLD_FALLBACK_LIBRARY_PATH="$WINE_APP/Contents/Resources/wine/lib${DYLD_FALLBACK_LIBRARY_PATH:+:$DYLD_FALLBACK_LIBRARY_PATH}:/usr/lib"
  if [ "${ROSETTA_ADVERTISE_AVX-unset}" = unset ]; then export ROSETTA_ADVERTISE_AVX=1
  elif [ -z "$ROSETTA_ADVERTISE_AVX" ] || [ "$ROSETTA_ADVERTISE_AVX" = 0 ]; then unset ROSETTA_ADVERTISE_AVX; fi
  CX_DEFAULT_PREFIX="$HOME/.wine-taf-cx"
  # bin/wine is a script here, so winetricks cannot tell the architecture and would look for a wine64 that does not
  # exist: installing DirectPlay into a new prefix failed. These two tell it where the programs are.
  export WINE_BIN="$(dirname "$WINE")/wine.real" WINESERVER_BIN="$(dirname "$WINE")/wineserver"
fi

# The bundled wine is x86_64 and needs Rosetta 2
if ! /usr/bin/arch -x86_64 /usr/bin/true 2>/dev/null; then
  /usr/bin/osascript -e 'display dialog "TA Forever needs Rosetta 2 to run the game through wine.\n\nInstall it in Terminal with:\nsoftwareupdate --install-rosetta" buttons {"OK"} with icon caution with title "TA Forever"' >/dev/null
fi

export WINEPREFIX="${WINEPREFIX:-${CX_DEFAULT_PREFIX:-$HOME/.wine-taf}}"
# One TA Forever per wine prefix: a second app (another build, with another wine) sharing the running wineserver
# freezes every wine program, so login (faf-uid.exe) hangs. $WINEPREFIX/.taf-client holds "<pid> <app path>" of the
# client using it; this script's PID becomes the client's through exec.
TAF_LOCK="$WINEPREFIX/.taf-client"
if [ -f "$TAF_LOCK" ]; then
  read -r other_pid other_app < "$TAF_LOCK"
  if [ -n "$other_pid" ] && [ "$other_pid" != "$$" ] && kill -0 "$other_pid" 2>/dev/null \
     && ps -p "$other_pid" -o command= 2>/dev/null | grep -q 'com.faforever.client.Main'; then
    echo "--- $other_app (pid $other_pid) already uses $WINEPREFIX; not starting a second copy"
    if [ "$other_app" = "$CONTENTS" ]; then
      /usr/bin/osascript -e 'display dialog "TA Forever is already running." buttons {"OK"} with title "TA Forever"' >/dev/null
    else
      /usr/bin/osascript -e "display dialog \"Another TA Forever is already running with the same wine setup:\n\n$other_app\n\nQuit it first. Two copies sharing one wine freeze each other (login hangs).\" buttons {\"OK\"} with icon caution with title \"TA Forever\"" >/dev/null
    fi
    exit 1
  fi
fi
mkdir -p "$WINEPREFIX" && echo "$$ $CONTENTS" > "$TAF_LOCK"
# A wineserver left running for this prefix by a different wine (another TA Forever build; dplaysvr.exe keeps it
# alive after a game) jams ours. Offer to stop it with its own wineserver -k.
OUR_WS_DIR="$(cd "$(dirname "$WINE")" && pwd -P)"
for ws_pid in $(/usr/bin/pgrep -x wineserver 2>/dev/null); do
  ws_cmd="$(ps -p "$ws_pid" -o comm= 2>/dev/null)"
  ps -E -p "$ws_pid" -o command= 2>/dev/null | grep -q "WINEPREFIX=$WINEPREFIX\( \|$\)" || continue
  ws_dir="$(cd "$(dirname "$ws_cmd")" 2>/dev/null && pwd -P)"
  [ -n "$ws_dir" ] && [ "$ws_dir" != "$OUR_WS_DIR" ] || continue
  echo "--- wineserver $ws_pid from $ws_dir (not ours) runs for $WINEPREFIX"
  answer="$(/usr/bin/osascript -e "button returned of (display dialog \"A different wine is still running for TA Forever's wine setup:\n\n$ws_dir\n\nIt will make login and games hang. Stop it now? (This ends any game still running in it.)\" buttons {\"Leave it\", \"Stop it\"} default button \"Stop it\" with icon caution with title \"TA Forever\")" 2>/dev/null)"
  if [ "$answer" = "Stop it" ]; then
    WINEPREFIX="$WINEPREFIX" "$ws_dir/wineserver" -k 2>/dev/null || kill "$ws_pid" 2>/dev/null
    echo "--- stopped it"
  fi
done
# Wine noise off unless asked for
export WINEDEBUG="${WINEDEBUG:--all}"

# A new prefix: create it without wine's Mono/Gecko installer prompts (they wait on a dialog; TA needs neither)
if [ ! -f "$WINEPREFIX/system.reg" ]; then
  echo "--- creating wine prefix $WINEPREFIX"
  WINEDLLOVERRIDES="mscoree,mshtml=" "$WINE" wineboot -u || echo "--- wineboot failed (exit $?)"
  "$(dirname "$WINE")/wineserver" -w 2>/dev/null || true
fi

# DirectPlay: Total Annihilation hosts and joins through DirectPlay, and wine's builtin dplayx cannot start the game
# from the lobby. Install Microsoft's DirectPlay DLLs into the prefix once (winetricks directplay, as on Linux).
# Wine's builtin DLLs carry "Wine builtin DLL" at offset 0x40 of their DOS stub; the native one does not.
DPLAYX="$WINEPREFIX/drive_c/windows/syswow64/dplayx.dll"
if [ ! -f "$DPLAYX" ] || [ "$(dd if="$DPLAYX" bs=1 skip=64 count=16 2>/dev/null)" = "Wine builtin DLL" ]; then
  WINETRICKS="$RES/winetricks/winetricks"
  [ -x "$WINETRICKS" ] || WINETRICKS="$(command -v winetricks || ls /opt/homebrew/bin/winetricks /usr/local/bin/winetricks 2>/dev/null | head -1)"
  if [ -n "$WINETRICKS" ]; then
    echo "--- installing DirectPlay into $WINEPREFIX with $WINETRICKS"
    # Homebrew's own prefix first (/usr/local on Intel), so an arm64 tool copied to /opt/homebrew is not picked there
    if [ "$(uname -m)" = x86_64 ]; then BREW_BIN="/usr/local/bin:/opt/homebrew/bin"; else BREW_BIN="/opt/homebrew/bin:/usr/local/bin"; fi
    PATH="$RES/winetricks:$(dirname "$WINE"):$BREW_BIN:$PATH" WINE="$WINE" WINESERVER="$(dirname "$WINE")/wineserver" \
      "$WINETRICKS" -q directplay || echo "--- winetricks directplay failed (exit $?)"
  else
    echo "--- DirectPlay is not installed in $WINEPREFIX and winetricks was not found (brew install winetricks cabextract)"
    /usr/bin/osascript -e 'display dialog "TA Forever needs Microsoft DirectPlay in its wine prefix to host and join games.\n\nInstall winetricks in Terminal with:\nbrew install winetricks cabextract\n\nthen start TA Forever again." buttons {"OK"} with icon caution with title "TA Forever"' >/dev/null &
  fi
fi

# cnc-ddraw: the ddraw.dll in each game folder only loads under wine when ddraw is overridden to native. Scope it
# to TotalA.exe so other programs keep wine's builtin ddraw.
if ! grep -A3 -F '[Software\\Wine\\AppDefaults\\TotalA.exe\\DllOverrides]' "$WINEPREFIX/user.reg" 2>/dev/null | grep -q '"ddraw"="native'; then
  echo "--- setting ddraw=native,builtin for TotalA.exe in $WINEPREFIX"
  "$WINE" reg add 'HKCU\Software\Wine\AppDefaults\TotalA.exe\DllOverrides' /v ddraw /t REG_SZ /d native,builtin /f >/dev/null 2>&1 \
    || echo "--- could not set the ddraw override"
fi

# TA input helper (mouse buttons -> keys, Cmd+P -> Pause): the wine wrapper starts it from ~/.taforever/mac-fixes/pausekey,
# where its settings (taf-input.ini) are kept. Install or update the exe; keep the player's settings once they exist.
PK_SRC="$RES/mac-fixes/pausekey"; PK_DIR="$DATA_DIR/mac-fixes/pausekey"
if [ -f "$PK_SRC/taf-input.exe" ]; then
  mkdir -p "$PK_DIR"
  cmp -s "$PK_SRC/taf-input.exe" "$PK_DIR/taf-input.exe" || { cp "$PK_SRC/taf-input.exe" "$PK_DIR/"; echo "--- installed $PK_DIR/taf-input.exe"; }
  [ -f "$PK_DIR/taf-input.ini" ] || cp "$PK_SRC/taf-input.ini" "$PK_DIR/"
  # the mice macOS sees, for the helper's settings window (wine only knows its own virtual mouse)
  if [ -f "$PK_SRC/list-mice.sh" ]; then
    cp "$PK_SRC/list-mice.sh" "$PK_DIR/"; chmod 755 "$PK_DIR/list-mice.sh"
    "$PK_DIR/list-mice.sh" > "$PK_DIR/mice.txt" 2>/dev/null || true
    echo "--- mice: $(tr '\n' ';' < "$PK_DIR/mice.txt")"
  fi
fi

# Native mouse-button remapper (TA Mouse Remap.app), when turned on in the Mouse buttons window ([native] enabled=1).
# It quits by itself once the client is gone (--parent-pid: this script's PID, which becomes the client's via exec).
MM_APP="$RES/mac-fixes/TA Mouse Remap.app"
if [ -d "$MM_APP" ] && grep -A3 -i '^\[native\]' "$PK_DIR/taf-input.ini" 2>/dev/null | grep -qiE '^enabled *= *1'; then
  echo "--- starting $MM_APP"
  /usr/bin/open -g -j "$MM_APP" --args --ini "$PK_DIR/taf-input.ini" --parent-pid $$ || echo "--- could not start the mouse remapper"
fi

# The client resolves lib/ and natives/ relative to the working directory
cd "$RES/app" || exit 1
exec "$JAVA" \
  -Xdock:name="$APP_NAME" -Xdock:icon="$RES/taf.icns" \
  -Xmx1024m -XX:ConcGCThreads=1 -XX:ParallelGCThreads=1 -XX:+UseG1GC -XX:+HeapDumpOnOutOfMemoryError \
  -javaagent:lib/webview-patch.jar \
  -DnativeDir=natives \
  -Dprism.dirtyopts=false -Dprism.forceGPU=true \
  -Djava.library.path=. \
  "-Dtaf.dataDir=$DATA_DIR" \
  "-Dtaf.wineCommand=$WINE" \
  "-Dtaf.winetricks=$RES/winetricks/winetricks" \
  -cp "lib/*" com.faforever.client.Main "$@"
LAUNCHER
sed -i '' -e "s/@APP_NAME@/$APP_NAME/" -e "s/@DATA_FOLDER@/$DATA_FOLDER/" "$CONTENTS/MacOS/taf-client"
chmod +x "$CONTENTS/MacOS/taf-client"

# Downloaded content carries quarantine flags; strip them and ad-hoc sign so Gatekeeper lets a local build run.
xattr -cr "$APP"
codesign --force --deep --sign - "$APP" >/dev/null 2>&1 || echo "    (ad-hoc codesign failed; the app still runs after: xattr -cr \"$APP\")"

echo "==> Done: $APP ($(du -sh "$APP" | cut -f1))"
echo "    JRE:  $JRE_NAME"
echo "    winetricks: $WINETRICKS_TAG$( [ -n "$CABEXTRACT" ] && echo ", cabextract bundled" )"
echo "    Wine: $WINE_TAG ($WINE_APP), prefix defaults to ~/.wine-taf"
echo "    Settings, logs and cache: ~/$DATA_FOLDER"
