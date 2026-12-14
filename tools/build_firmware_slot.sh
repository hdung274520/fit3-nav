#!/usr/bin/env bash
set -euo pipefail

# Build an Application Hub firmware package on a slot other than World Clock
# (default: Calculator, 0x8c) so Samsung's stock World Clock stays untouched.
# Requires your own copy of stock-aza3.bin (R390XXU0AZA3).

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOOLKIT="${FIT3_TOOLKIT_DIR:-$ROOT/third_party/fit3-toolkit}"

STOCK="${1:-}"
SLOT="${2:-Calculator}"
LABEL="${3:-Fit3 Hub}"
OUT="$ROOT/build/hub-$(echo "$SLOT" | tr '[:upper:] ' '[:lower:]-').bin"

if [[ -z "$STOCK" || ! -f "$STOCK" ]]; then
    echo "Usage: $0 <path/to/stock-aza3.bin> [SlotName] [Label]" >&2
    echo "Example: $0 ~/stock-aza3.bin Calculator 'Fit3 Hub'" >&2
    echo "Example: $0 ~/stock-aza3.bin 'Camera Remote' 'Fit3 Hub'" >&2
    exit 1
fi

command -v arm-none-eabi-gcc >/dev/null || {
    echo "Missing arm-none-eabi-gcc" >&2
    exit 1
}
python3 -c "import numpy, PIL" 2>/dev/null || {
    echo "Missing numpy/Pillow" >&2
    exit 1
}

if [[ ! -d "$TOOLKIT" ]]; then
    mkdir -p "$(dirname "$TOOLKIT")"
    git clone --depth 1 https://github.com/yksen/fit3-toolkit.git "$TOOLKIT"
fi

mkdir -p "$ROOT/build"
python3 -I "$TOOLKIT/src/build_firmware.py" \
    "$STOCK" "$OUT" \
    --slot "$SLOT" \
    --label "$LABEL"

echo "Built: $OUT (replaces '$SLOT', keeps World Clock intact!)"
echo "To flash from Linux PC (close Galaxy Wearable first):"
echo "  export F3_ADDR=AA:BB:CC:DD:EE:FF"
echo "  python3 -I $TOOLKIT/src/device/f3_flash.py $OUT --upload --verify --start-update"
echo "Or copy $OUT to your phone and flash via fit3-toolkit -> Debug tab."
