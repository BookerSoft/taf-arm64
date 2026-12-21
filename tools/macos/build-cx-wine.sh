#!/bin/bash
# Builds CodeWeavers' FOSS CrossOver wine (26.3.0 sources) as an x86_64 (native on Intel, Rosetta on Apple Silicon) wow64 wine for TA Forever, with
# DXMT v0.80 added as builtin DLLs, so cnc-ddraw's Direct3D 11 renderer reaches Metal without the CrossOver app.
# CrossOver's winemac.drv already exports macdrv_functions (dlls/winemac.drv/d3dmetal.c), which DXMT needs.
#
# Usage: build-cx-wine.sh [WORKDIR]     (default /Volumes/untitled/wine-build; log: WORKDIR/build.log)
# Needs: Xcode command line tools, Homebrew bison flex pkgconf mingw-w64 lld (arm64 or Intel Homebrew: they only run
# on the build machine). Only x86_64 dependency built here: FreeType (from CrossOver's own sources).
set -euo pipefail

W="${1:-/Volumes/untitled/wine-build}"
SRC_TGZ="${SRC_TGZ:-$HOME/Git-projects/taf-arm64/wine-build-src/crossover-sources-26.3.0.tar.gz}"
# Official copy: https://media.codeweavers.com/pub/crossover/source/crossover-sources-26.3.0.tar.gz
SRC_SHA256=ac99c8ca4b3848f3e81784135f023df266b61c2345726ea55a50b3e030dd6872
DXMT_URL=https://github.com/3Shain/dxmt/releases/download/v0.80/dxmt-v0.80-builtin.tar.gz
DXMT_SHA256=8f260e36b5739e68f3bad613381441385c4dc7b85b78ba8de653d5a6a264529d
JOBS="${JOBS:-$(sysctl -n hw.ncpu)}"

# Homebrew is /opt/homebrew on Apple Silicon and /usr/local on Intel
BREW="$(brew --prefix 2>/dev/null || echo /opt/homebrew)"
export PATH="$BREW/opt/bison/bin:$BREW/opt/flex/bin:$BREW/bin:$PATH"
export CC="clang -arch x86_64" CXX="clang++ -arch x86_64" OBJC="clang -arch x86_64"
export MACOSX_DEPLOYMENT_TARGET=11.0
step() { echo; echo "=== $(date '+%H:%M:%S') $*"; }

mkdir -p "$W"
cd "$W"
step "sources"
echo "$SRC_SHA256  $SRC_TGZ" | shasum -a 256 -c -
if [ ! -d sources/wine ]; then
  tar -xzf "$SRC_TGZ" sources/wine sources/freetype
fi

step "FreeType (x86_64)"
DEPS="$W/deps"
if [ ! -f "$DEPS/lib/libfreetype.dylib" ]; then
  # CMake: FreeType's configure/autogen wants a git checkout for its dlg submodule
  CMAKE="$(command -v cmake)"
  rm -rf "$W/freetype-build"
  "$CMAKE" -S "$W/sources/freetype" -B "$W/freetype-build" -DCMAKE_INSTALL_PREFIX="$DEPS" \
    -DCMAKE_OSX_ARCHITECTURES=x86_64 -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
    -DFT_DISABLE_ZLIB=ON -DFT_DISABLE_BZIP2=ON -DFT_DISABLE_PNG=ON -DFT_DISABLE_HARFBUZZ=ON -DFT_DISABLE_BROTLI=ON
  "$CMAKE" --build "$W/freetype-build" -j "$JOBS"
  "$CMAKE" --install "$W/freetype-build"
  cd "$W"
fi

# FreeType's CMake build names itself @rpath/libfreetype.6.dylib; give it an absolute name so wine's build tools
# (sfnt2fon) and wine itself find it, and let build tools find it either way.
install_name_tool -id "$DEPS/lib/libfreetype.6.dylib" "$DEPS/lib/libfreetype.6.dylib"
export DYLD_FALLBACK_LIBRARY_PATH="$DEPS/lib"

step "wine configure (wow64: i386 + x86_64 PE, x86_64 unix)"
mkdir -p "$W/build"
cd "$W/build"
if [ ! -f Makefile ]; then
  arch -x86_64 ../sources/wine/configure --prefix="$W/install" --enable-archs=i386,x86_64 \
    --without-x --without-gstreamer --without-gnutls --without-sdl --without-cups --without-sane --without-krb5 \
    --without-pcap --without-usb --without-v4l2 --without-capi --without-gphoto --without-netapi --without-pulse \
    --without-oss --without-alsa --without-udev --without-dbus --without-wayland --without-vulkan \
    FREETYPE_CFLAGS="-I$DEPS/include/freetype2" FREETYPE_LIBS="-L$DEPS/lib -lfreetype"
fi

# CrossOver's win32u/vulkan.c uses SONAME_LIBVULKAN even when built --without-vulkan
grep -q '^#define SONAME_LIBVULKAN' include/config.h || \
  sed -i '' 's|^/\* #undef SONAME_LIBVULKAN \*/|#define SONAME_LIBVULKAN "libvulkan.1.dylib"|' include/config.h

step "wine build (-j$JOBS)"
arch -x86_64 make -j"$JOBS"
step "wine install"
make install
cp "$DEPS"/lib/libfreetype*.dylib "$W/install/lib/" 2>/dev/null || true

step "DXMT v0.80 (builtin)"
mkdir -p "$W/dxmt"
cd "$W/dxmt"
[ -f dxmt.tar.gz ] || curl -sSL -o dxmt.tar.gz "$DXMT_URL"
echo "$DXMT_SHA256  dxmt.tar.gz" | shasum -a 256 -c -
tar -xzf dxmt.tar.gz
LIBWINE="$W/install/lib/wine"
for arch in i386-windows x86_64-windows x86_64-unix; do
  found=$(find "$W/dxmt" -type d -name "$arch" | head -1)
  [ -n "$found" ] && cp -v "$found"/* "$LIBWINE/$arch/"
done

step "done"
"$W/install/bin/wine" --version || true
nm -gU "$LIBWINE/x86_64-unix/winemac.so" | grep -c macdrv_functions || true
ls "$LIBWINE/i386-windows" | grep -E '^(d3d11|dxgi|winemetal)\.dll$' || true
