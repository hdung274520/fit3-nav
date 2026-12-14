#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOOLKIT="${FIT3_TOOLKIT_DIR:-$ROOT/third_party/fit3-toolkit}"
OUT="$ROOT/build/fit3nav.f3x"

command -v arm-none-eabi-gcc >/dev/null || {
    echo "Missing arm-none-eabi-gcc. Install via: sudo apt install gcc-arm-none-eabi binutils-arm-none-eabi" >&2
    exit 1
}

python3 -c "import numpy, PIL" 2>/dev/null || {
    echo "Missing numpy/Pillow for fit3-toolkit icon encoder. Install via: pip install numpy pillow" >&2
    exit 1
}

if [[ ! -d "$TOOLKIT" ]]; then
    mkdir -p "$(dirname "$TOOLKIT")"
    git clone --depth 1 https://github.com/yksen/fit3-toolkit.git "$TOOLKIT"
fi

python3 "$ROOT/tools/gen_arrows.py"
FIT3_TOOLKIT_DIR="$TOOLKIT" python3 "$ROOT/tools/gen_vi_font.py"
mkdir -p "$ROOT/build"

python3 -I "$TOOLKIT/src/f3x/build_f3x.py" \
    "$ROOT/watch/fit3nav.c" \
    "$OUT" \
    --name "Fit3Nav" \
    --icon "$ROOT/watch/fit3nav_icon.png"

python3 -I "$TOOLKIT/src/f3x/build_f3x.py" --check "$OUT"
echo "Done: $OUT"
