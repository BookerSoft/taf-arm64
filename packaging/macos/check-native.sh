#!/bin/bash
# Shows which TA Forever client runs on this Mac and how it started the last games. Reads only; prints no tokens or names.
echo "Mac: $(uname -m), macOS $(sw_vers -productVersion)"
for a in /Applications/TA*Forever*.app "$HOME"/Applications/TA*Forever*.app "$HOME"/Downloads/TA*Forever*.app "$HOME"/Desktop/TA*Forever*.app; do
  [ -d "$a" ] || continue
  R="$a/Contents/Resources/app"; H=no; [ -x "$R/natives/bin/ta-native/talauncher" ] && H=yes
  O=no; grep -q 'taforever-native' "$a/Contents/MacOS/taf-client" 2>/dev/null && O=yes
  echo "App: $a | version $(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$a/Contents/Info.plist" 2>/dev/null) | native launcher inside: $H | own folder: $O"
done
echo "Running client: $(ps -Ao comm | grep -E 'TA .*app/Contents/Resources/jre/|ta-native$' | sort -u | tr '\n' ';')"
echo "Homebrew Qt 5: $([ -d /opt/homebrew/opt/qt@5 ] && echo yes || echo no)"
for d in "$HOME/.taforever-native" "$HOME/.taforever"; do
  [ -d "$d" ] || continue
  echo "== $d (last log: $(stat -f %Sm "$d/logs/client.log" 2>/dev/null))"
  grep -o '"installedExePath": *"[^"]*"' "$d/client.prefs" | cut -d'"' -f4 | sort -u | while read -r p; do
    echo "game: $p | $(file -b "$p" 2>/dev/null | head -1 | cut -c1-60) | ta-native beside it: $([ -x "$(dirname "$p")/ta-native" ] && echo yes || echo no)"; done
  grep -aE '\[startGame\] ratingType|not used for rated|instead$|which is in none of these|Game could not be started|--bindport|--registerdplay|Mod test' "$d/logs/client.log" 2>/dev/null \
    | grep -av 'Message from server' | tail -12 | sed -E 's/^([0-9-]+ [0-9:]+).* : /\1 /; s/(--hashtoken|--hashendpoint)[^-]*//g; s#eyJ[A-Za-z0-9_.-]+#(hidden)#g' \
    | sed -E 's#\[/usr/bin/env.*(talauncher|gpgnet4ta|TotalA|ta-native)(\.exe)?#[WINE \1\2#' | cut -c1-230
done
