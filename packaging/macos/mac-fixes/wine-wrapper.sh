#!/bin/bash
# TA Forever: rewrite --gamepath arguments that point into an external volume (seen by wine as Z:\Volumes\<vol>\...
# or /Volumes/<vol>/...) to the drive letter mapped to that volume in the prefix (dosdevices/<x>: -> /Volumes/<vol>).
# TA's demo recorder (tplayx.dll) crashes when GetVolumeInformation is asked about Z:\Volumes\<vol>\ (ERROR_DIR_NOT_ROOT),
# and unix /Volumes/... paths resolve against the current drive (wrong when the cwd is on the mapped volume).
REAL="$(dirname "$0")/wine.real"
# bash is a system binary, so macOS dropped DYLD_* on the way here: point wine at its own lib/ (FreeType) again.
export DYLD_FALLBACK_LIBRARY_PATH="$(cd "$(dirname "$0")/../lib" && pwd):/usr/lib${DYLD_FALLBACK_LIBRARY_PATH:+:$DYLD_FALLBACK_LIBRARY_PATH}"
DOSDEV="${WINEPREFIX:-$HOME/.wine}/dosdevices"
to_drive() {
  local p="$1" rest vol link target
  case "$p" in
    'Z:\Volumes\'*) rest="${p#Z:\\Volumes\\}"; vol="${rest%%\\*}"; [ "$vol" = "$rest" ] && rest="" || rest="${rest#*\\}" ;;
    /Volumes/*) rest="${p#/Volumes/}"; vol="${rest%%/*}"; [ "$vol" = "$rest" ] && rest="" || rest="${rest#*/}"; rest="${rest//\//\\}" ;;
    *) printf '%s' "$p"; return ;;
  esac
  for link in "$DOSDEV"/?:; do
    target="$(readlink "$link" 2>/dev/null)" || continue
    if [ "$target" = "/Volumes/$vol" ]; then printf '%s\\%s' "$(basename "$link" | tr a-z A-Z)" "$rest"; return; fi
  done
  printf '%s' "$p"
}
args=(); prev=""
for a in "$@"; do
  case "$prev" in --gamepath|--thumb|--featurescachedir) a="$(to_drive "$a")" ;; esac
  args+=("$a"); prev="$a"
done
# Input helper (Cmd+P -> Pause, mouse button mapping; settings in taf-input.ini): start it beside the game lobby
# (gpgnet4ta.exe) or a game started directly (TotalA.exe, e.g. from Mod Test); it exits when the game is gone, and a
# second copy exits at once (named mutex). TAF_INPUT_LOG=1 logs what it sees to taf-input.log next to it.
PAUSEKEY="${TAF_DATA_DIR:-$HOME/.taforever}/mac-fixes/pausekey/taf-input.exe"
case "$1" in
  *gpgnet4ta.exe|*[Tt]otal[Aa].exe|*TOTALA.EXE|*[Tt][Aa]-[Nn]ative.exe|*TA-NATIVE.EXE)
    if [ -f "$PAUSEKEY" ]; then
      [ -x "$(dirname "$PAUSEKEY")/list-mice.sh" ] && "$(dirname "$PAUSEKEY")/list-mice.sh" > "$(dirname "$PAUSEKEY")/mice.txt" 2>/dev/null
      PK_ARGS=(); [ "${TAF_INPUT_LOG:-0}" = 1 ] && PK_ARGS=(--log)
      (cd "$(dirname "$PAUSEKEY")" && nohup "$REAL" "$PAUSEKEY" "${PK_ARGS[@]}" >/dev/null 2>&1 &)
    fi ;;
esac
exec "$REAL" "${args[@]}"
