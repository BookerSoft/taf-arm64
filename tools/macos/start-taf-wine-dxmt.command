#!/bin/bash
# Starts TA Forever (v8 build) with Heroic's Gcenx wine-staging 11.13 + DXMT (Direct3D 10/11 on Metal) and the test
# prefix ~/.wine-taf-dxmt, for cnc-ddraw's renderer=direct3d11. Quit TA Forever first.
# DXMT writes its log to ~/.taforever/logs/dxmt (if there is nothing there, DXMT was not used).
# To go back: quit TA Forever and open it normally (uses ~/.taforever/wine-default.conf, or the bundled wine 11.21).
APP="$HOME/Git-projects/taf-arm64/downlords-taf-client-v8/build/macos/TA Forever.app"
WINE_DXMT="$HOME/Library/Application Support/heroic/tools/wine/Wine-11.13-DXMT/Contents/Resources/wine/bin/wine"
mkdir -p "$HOME/.taforever/logs/dxmt"
open -n --env TAF_WINE="$WINE_DXMT" --env WINEPREFIX="$HOME/.wine-taf-dxmt" \
  --env DXMT_LOG_LEVEL=info --env DXMT_LOG_PATH="$HOME/.taforever/logs/dxmt" "$APP"
