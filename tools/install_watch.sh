#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOOLKIT="${FIT3_TOOLKIT_DIR:-$ROOT/third_party/fit3-toolkit}"
F3X="${1:-$ROOT/build/fit3nav.f3x}"

if [[ -z "${F3_ADDR:-}" ]]; then
    echo "Set your Galaxy Fit3 Bluetooth MAC first: export F3_ADDR=AA:BB:CC:DD:EE:FF" >&2
    exit 1
fi
[[ -f "$F3X" ]] || { echo "Missing $F3X — run tools/build_watch.sh first." >&2; exit 1; }
[[ -d "$TOOLKIT" ]] || { echo "Missing $TOOLKIT — run tools/build_watch.sh first." >&2; exit 1; }

echo "Reminder: close Samsung Galaxy Wearable on your phone and open the Application Hub on Fit3 at least once."
python3 -I "$TOOLKIT/src/device/f3x_install.py" install "$F3X" --addr "$F3_ADDR"
