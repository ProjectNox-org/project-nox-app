#!/usr/bin/env bash
# Captures the main screen of Nox on a connected device/emulator in two device profiles:
#   tablet: the device's own display (landscape on Waydroid)
#   phone : forced 1080x2340 @ 420dpi (smallestScreenWidthDp ~411, portrait)
#
# Usage: scripts/device-layout-check.sh [output-dir] [serial]
# Output dir defaults to a fresh mktemp directory (not the repo), so the git tree stays clean.
# Display size/density overrides are reset on exit.
set -euo pipefail

PKG="${NOX_PACKAGE:-org.projectnox.nox.dev}"
ACTIVITY="$PKG/eu.kanade.tachiyomi.ui.main.MainActivity"
OUT="${1:-$(mktemp -d)}"
SERIAL="${2:-}"

adb_cmd() {
    if [[ -n "$SERIAL" ]]; then adb -s "$SERIAL" "$@"; else adb "$@"; fi
}

reset_display() {
    adb_cmd shell wm size reset >/dev/null 2>&1 || true
    adb_cmd shell wm density reset >/dev/null 2>&1 || true
}
trap reset_display EXIT

capture() {
    local name="$1"
    adb_cmd shell am start -n "$ACTIVITY" >/dev/null
    sleep 6
    adb_cmd exec-out screencap -p > "$OUT/$name.png"
    echo "captured $OUT/$name.png"
}

mkdir -p "$OUT"

reset_display
capture "tablet"

adb_cmd shell wm size 1080x2340
adb_cmd shell wm density 420
capture "phone"
