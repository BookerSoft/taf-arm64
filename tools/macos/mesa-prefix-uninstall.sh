#!/bin/bash
# Undoes mesa-prefix-install.sh: restores wine's builtin opengl32.dll in the prefix's 32-bit system folder and removes
# Mesa's libgallium_wgl.dll there. The TotalA.exe DllOverrides can stay (native,builtin falls back to builtin).
# Usage: mesa-prefix-uninstall.sh [prefix ...]   (default: ~/.wine-taf ~/.wine-taf-1113)
set -u
[ $# -gt 0 ] || set -- "$HOME/.wine-taf" "$HOME/.wine-taf-1113"
for prefix in "$@"; do
  dir="$prefix/drive_c/windows/syswow64"
  [ -d "$dir" ] || dir="$prefix/drive_c/windows/system32"
  if [ -f "$dir/opengl32.dll.wine-builtin.bak" ]; then
    mv -f "$dir/opengl32.dll.wine-builtin.bak" "$dir/opengl32.dll"
    echo "restored wine's opengl32.dll in $dir"
  fi
  if [ -f "$dir/libgallium_wgl.dll.wine-builtin.bak" ]; then
    mv -f "$dir/libgallium_wgl.dll.wine-builtin.bak" "$dir/libgallium_wgl.dll"
  else
    rm -f "$dir/libgallium_wgl.dll"
  fi
done
