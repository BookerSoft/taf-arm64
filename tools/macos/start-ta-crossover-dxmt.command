#!/bin/bash
# Runs TotalA.exe from ~/TA-noTDraw-test in the CrossOver 26.3 bottle "TAF-DXMT-test" (DXMT on, CX_GRAPHICS_BACKEND=dxmt),
# so cnc-ddraw's renderer=direct3d11 goes through DXMT to Metal. Quit any running TA first.
# DXMT's log goes to ~/.taforever/logs/dxmt-cx (files there mean DXMT was used); wine output to
# ~/.taforever/logs/crossover-dxmt.log.
LOGDIR="$HOME/.taforever/logs/dxmt-cx"
mkdir -p "$LOGDIR"
cd "$HOME/TA-noTDraw-test" || exit 1
DXMT_LOG_LEVEL=info DXMT_LOG_PATH="$LOGDIR" \
  /Applications/CrossOver.app/Contents/SharedSupport/CrossOver/bin/wine --bottle TAF-DXMT-test \
  --workdir "$HOME/TA-noTDraw-test" "$HOME/TA-noTDraw-test/TotalA.exe" > "$HOME/.taforever/logs/crossover-dxmt.log" 2>&1 &
echo "TA started in the CrossOver bottle TAF-DXMT-test. This window can be closed."
