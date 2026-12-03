#!/bin/bash
# Starts TA Forever (v8 build) with Gcenx wine-staging 11.13 and its own prefix copy ~/.wine-taf-1113.
# Quit TA Forever first. To go back to the bundled wine 11.21 and ~/.wine-taf, just open TA Forever normally.
APP="$HOME/Git-projects/taf-arm64/downlords-taf-client-v8/build/macos/TA Forever.app"
open -n --env TAF_WINE=/Applications/Wine-11.13/Contents/Resources/wine/bin/wine \
  --env WINEPREFIX="$HOME/.wine-taf-1113" "$APP"
