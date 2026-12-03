#!/bin/bash
# Builds a self-contained "TA Forever.app" for Apple Silicon (arm64) Macs:
#   - the TAF client built with -PjavafxPlatform=mac-aarch64 (JavaFX arm64 natives)
#   - an arm64 Temurin JRE (from the Adoptium API, SHA-256 checked)
#   - the latest Gcenx wine-staging build (github.com/Gcenx/macOS_Wine_builds, digest checked when GitHub
#     publishes one). Wine runs the Windows helpers (faf-uid.exe, gpgnet4ta.exe, maptool.exe, talauncher.exe)
#     and TotalA.exe. Gcenx wine is x86_64, so it runs under Rosetta 2.
#
# Usage (from the repository root, on macOS):
#   packaging/macos/make-app.sh [--version 2026.12.1] [--jre 21] [--out build/macos] [--skip-build]
#
# Building needs a JDK 19 or 20 (the Gradle 8.3 wrapper does not run on 21+). Set BUILD_JAVA_HOME, or the
# script asks /usr/libexec/java_home for 20, then 19. The bundled runtime (--jre) can be newer; default 21 LTS.
# Set GITHUB_TOKEN to avoid GitHub API rate limits.
set -euo pipefail

VERSION="unspecified"
JRE_FEATURE="21"
OUT="build/macos"
SKIP_BUILD=false
APP_NAME="TA Forever"
BUNDLE_ID="com.taforever.client"

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --jre) JRE_FEATURE="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=true; shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

[ "$(uname -s)" = "Darwin" ] || { echo "Run this on macOS." >&2; exit 1; }
[ -f build.gradle ] || { echo "Run this from the repository root." >&2; exit 1; }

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

# ---------------------------------------------------------------- 1. client
if [ "$SKIP_BUILD" = false ]; then
  if [ -z "${BUILD_JAVA_HOME:-}" ]; then
    BUILD_JAVA_HOME="$(/usr/libexec/java_home -v 20 2>/dev/null || /usr/libexec/java_home -v 19 2>/dev/null || true)"
  fi
  [ -n "$BUILD_JAVA_HOME" ] || { echo "Need a JDK 19/20 to build; set BUILD_JAVA_HOME." >&2; exit 1; }
  echo "==> Building client with $BUILD_JAVA_HOME"
  JAVA_HOME="$BUILD_JAVA_HOME" ./gradlew -Pversion="$VERSION" -PjavafxPlatform=mac-aarch64 installDist --no-daemon
fi
DIST="$REPO/build/install/downlords-faf-client"
NATIVE="$REPO/build/resources/native"
[ -d "$DIST" ] && [ -d "$NATIVE" ] || { echo "No build output in $DIST / $NATIVE." >&2; exit 1; }
# installDist puts the jars either directly in $DIST or in $DIST/lib
if [ -d "$DIST/lib" ]; then JARS="$DIST/lib"; else JARS="$DIST"; fi
ls "$JARS"/javafx-graphics-*-mac-aarch64.jar >/dev/null 2>&1 || {
  echo "The build is not mac-aarch64 (no javafx-graphics-*-mac-aarch64.jar). Rebuild without --skip-build." >&2; exit 1; }

# ---------------------------------------------------------------- 2. JRE
echo "==> Temurin $JRE_FEATURE JRE (mac/aarch64)"
curl -fsSL "https://api.adoptium.net/v3/assets/latest/$JRE_FEATURE/hotspot?architecture=aarch64&image_type=jre&os=mac&vendor=eclipse" \
  -o "$WORK/jre.json"
JRE_URL="$(json_eval "$WORK/jre.json" "j.filter(function(a){return a.binary.package.name.match(/\\.tar\\.gz\$/)})[0].binary.package.link")"
JRE_SHA="$(json_eval "$WORK/jre.json" "j.filter(function(a){return a.binary.package.name.match(/\\.tar\\.gz\$/)})[0].binary.package.checksum")"
JRE_NAME="$(json_eval "$WORK/jre.json" "j[0].release_name")"
[ -n "$JRE_URL" ] || { echo "No Temurin $JRE_FEATURE JRE for mac/aarch64 found." >&2; exit 1; }
if [ ! -f "$WORK/jre-$JRE_NAME.tar.gz" ]; then
  curl -fL --retry 3 -o "$WORK/jre-$JRE_NAME.tar.gz" "$JRE_URL"
fi
check_sha256 "$WORK/jre-$JRE_NAME.tar.gz" "$JRE_SHA"
echo "    $JRE_NAME"

# ---------------------------------------------------------------- 3. wine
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

tar -xzf "$WORK/jre-$JRE_NAME.tar.gz" -C "$RES/jre" --strip-components 1
[ -x "$RES/jre/Contents/Home/bin/java" ] || { echo "Unexpected JRE layout." >&2; exit 1; }

tar -xJf "$WORK/$WINE_ASSET" -C "$RES/wine"
WINE_APP="$(cd "$RES/wine" && ls -d *.app | head -1)"
[ -x "$RES/wine/$WINE_APP/Contents/Resources/wine/bin/wine" ] || { echo "Unexpected wine layout in $WINE_ASSET." >&2; exit 1; }
echo "$WINE_TAG $WINE_ASSET" > "$RES/wine/VERSION"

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
  <key>LSArchitecturePriority</key><array><string>arm64</string></array>
  <key>NSHighResolutionCapable</key><true/>
</dict>
</plist>
PLIST

# The launcher. Same VM options as taf-java-client.vmoptions, but with the bundled JRE and wine.
cat > "$CONTENTS/MacOS/taf-client" <<'LAUNCHER'
#!/bin/bash
CONTENTS="$(cd "$(dirname "$0")/.." && pwd)"
RES="$CONTENTS/Resources"
LOG_DIR="$HOME/Library/Logs/TAForever"
mkdir -p "$LOG_DIR"
exec >>"$LOG_DIR/launcher.log" 2>&1
echo "=== $(date) starting $CONTENTS"

JAVA="$RES/jre/Contents/Home/bin/java"
WINE_APP="$(ls -d "$RES"/wine/*.app 2>/dev/null | head -1)"
WINE="$WINE_APP/Contents/Resources/wine/bin/wine"

# The bundled wine is x86_64 and needs Rosetta 2
if ! /usr/bin/arch -x86_64 /usr/bin/true 2>/dev/null; then
  /usr/bin/osascript -e 'display dialog "TA Forever needs Rosetta 2 to run the game through wine.\n\nInstall it in Terminal with:\nsoftwareupdate --install-rosetta" buttons {"OK"} with icon caution with title "TA Forever"' >/dev/null
fi

export WINEPREFIX="${WINEPREFIX:-$HOME/.wine-taf}"
# Wine noise off unless asked for
export WINEDEBUG="${WINEDEBUG:--all}"

# The client resolves lib/ and natives/ relative to the working directory
cd "$RES/app" || exit 1
exec "$JAVA" \
  -Xdock:name="TA Forever" -Xdock:icon="$RES/taf.icns" \
  -Xmx1024m -XX:ConcGCThreads=1 -XX:ParallelGCThreads=1 -XX:+UseG1GC -XX:+HeapDumpOnOutOfMemoryError \
  -javaagent:lib/webview-patch.jar \
  -DnativeDir=natives \
  -Dprism.dirtyopts=false -Dprism.forceGPU=true \
  -Djava.library.path=. \
  "-Dtaf.wineCommand=$WINE" \
  -cp "lib/*" com.faforever.client.Main "$@"
LAUNCHER
chmod +x "$CONTENTS/MacOS/taf-client"

# Downloaded content carries quarantine flags; strip them and ad-hoc sign so Gatekeeper lets a local build run.
xattr -cr "$APP"
codesign --force --deep --sign - "$APP" >/dev/null 2>&1 || echo "    (ad-hoc codesign failed; the app still runs after: xattr -cr \"$APP\")"

echo "==> Done: $APP ($(du -sh "$APP" | cut -f1))"
echo "    JRE:  $JRE_NAME"
echo "    Wine: $WINE_TAG ($WINE_APP), prefix defaults to ~/.wine-taf"
echo "    Logs: ~/Library/Logs/TAForever/launcher.log and ~/.taforever/logs/client.log"
