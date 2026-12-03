#!/bin/bash
# Puts Mesa's 32-bit opengl32.dll + libgallium_wgl.dll into a wine prefix's 32-bit system folder (syswow64), so
# cnc-ddraw in TotalA.exe (which loads opengl32 from the system folder) gets Mesa instead of wine's builtin opengl32.
# Usage: mesa-prefix-install.sh [prefix ...]   (default: ~/.wine-taf ~/.wine-taf-1113)
# Undo:  mesa-prefix-uninstall.sh [prefix ...]
# A "wineboot -u" (prefix update, e.g. after switching wine versions) puts wine's builtin opengl32.dll back; run this again.
set -u
MESA="$HOME/Git-projects/taf-arm64/tools/mesa3d-26.3.1/extracted/x86"
[ $# -gt 0 ] || set -- "$HOME/.wine-taf" "$HOME/.wine-taf-1113"
for prefix in "$@"; do
  dir="$prefix/drive_c/windows/syswow64"
  [ -d "$dir" ] || dir="$prefix/drive_c/windows/system32"
  if [ ! -f "$prefix/user.reg" ]; then echo "skip $prefix: not a wine prefix"; continue; fi
  [ -f "$prefix/user.reg.before-mesa-syswow64.bak" ] || cp -p "$prefix/user.reg" "$prefix/user.reg.before-mesa-syswow64.bak"
  for f in opengl32.dll libgallium_wgl.dll; do
    if [ -f "$dir/$f" ] && ! cmp -s "$MESA/$f" "$dir/$f" && [ ! -f "$dir/$f.wine-builtin.bak" ]; then
      cp -p "$dir/$f" "$dir/$f.wine-builtin.bak"
    fi
    cp "$MESA/$f" "$dir/$f"
  done
  # native first for TotalA.exe (wine edits user.reg only while no wineserver runs for the prefix, so use "wine reg"
  # when a wine is given in $WINE, else edit the file directly)
  if [ -n "${WINE:-}" ]; then
    for v in opengl32 libgallium_wgl; do
      WINEPREFIX="$prefix" WINEDEBUG=-all "$WINE" reg add 'HKCU\Software\Wine\AppDefaults\TotalA.exe\DllOverrides' \
        /v $v /t REG_SZ /d native,builtin /f >/dev/null 2>&1
    done
  fi
  echo "Mesa installed in $dir"
done
