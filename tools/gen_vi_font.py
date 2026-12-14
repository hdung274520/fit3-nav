#!/usr/bin/env python3
"""Generate watch/vi_font.h with ASCII + all 134 Vietnamese diacritic characters using fit3-toolkit's mkfont.py."""
import os, sys

VI_CHARS = (
    "àáảãạăằắẳẵặâầấẩẫậ"
    "èéẻẽẹêềếểễệ"
    "ìíỉĩị"
    "òóỏõọôồốổỗộơờớởỡợ"
    "ùúủũụưừứửữự"
    "ỳýỷỹỵđ"
)
VI_ALL = VI_CHARS + VI_CHARS.upper()

FONT_CANDIDATES = [
    "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF/Roboto-Medium.ttf",
    "/usr/share/fonts/truetype/roboto/Roboto-Medium.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf",
    "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]


def pick_font(mkfont):
    want = {ord(c) for c in VI_ALL}
    for path in FONT_CANDIDATES:
        if os.path.isfile(path) and want.issubset(mkfont.ttf_codepoints(path)):
            return path
    raise SystemExit("No TTF font with full Vietnamese coverage found")


def main():
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    toolkit = os.environ.get("FIT3_TOOLKIT_DIR", os.path.join(root, "third_party", "fit3-toolkit"))
    assets_dir = os.path.join(toolkit, "src", "assets")
    if not os.path.isdir(assets_dir):
        raise SystemExit(f"Missing fit3-toolkit assets dir: {assets_dir}")
    sys.path.insert(0, assets_dir)
    import mkfont

    ttf = pick_font(mkfont)
    out = os.path.join(root, "watch", "vi_font.h")

    # Try highest quality that fits comfortably inside 32 KB .f3x image budget
    chosen = None
    for size, bpp in ((24, 2), (22, 2), (20, 2), (24, 1)):
        f = mkfont.build(ttf, size, extra=VI_ALL, bpp=bpp, polish=False)
        est_bytes = len(f["bitmap"]) + len(f["glyphs"]) * 16 + len(f["cmaps"]) * 24
        print(f"candidate {os.path.basename(ttf)} {size}px bpp={bpp}: ~{est_bytes} B")
        if est_bytes <= 15500:
            chosen = f
            break
    if chosen is None:
        chosen = f

    open(out, "w", encoding="utf-8").write(mkfont.emit(chosen, "VI"))
    print(
        f"wrote {out} from {os.path.basename(ttf)}: {chosen['size']}px, bpp={chosen['bpp']}, "
        f"{len(chosen['cps'])} glyphs, bitmap={len(chosen['bitmap'])} B"
    )


if __name__ == "__main__":
    main()
