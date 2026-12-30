#!/usr/bin/env python3
"""Run the packaged build/fit3nav.f3x (real Cortex-M4 code) on the PC and draw its 256x402 screen.

    pip install unicorn pillow
    python3 tools/sim_watch.py out_dir nav1.dat [nav2.dat ...]

For each nav.dat: out_dir/<name>.png (what opens) <name>_wide.png (after swiping up) and
<name>_tap.png (after tapping the screen centre).
The firmware's LVGL is replaced by a small model of the calls the app makes, so text metrics are close, not exact.
"""
import os, struct, sys
from PIL import Image, ImageDraw, ImageFont
import unicorn as uc
import unicorn.arm_const as A

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TOOLKIT = os.environ.get("FIT3_TOOLKIT_DIR", os.path.join(ROOT, "third_party", "fit3-toolkit"))
sys.path.insert(0, os.path.join(TOOLKIT, "src", "f3x"))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import f3x
import gen_vi_font

W, H = 256, 402
FW, HEAP, STACK, IMAGE = 0x2C000000, 0x20200000, 0x20180000, 0x20300000
FONT_TABLE, FONT_SIZES = 0x2010B0E0, (86, 48, 44, 40, 36, 32, 30, 28, 24, 23, 20)
HIDDEN, CLICKABLE, CLICKED = 1, 2, 7


class Obj:
    def __init__(self, parent, kind):
        self.parent, self.kind, self.kids = parent, kind, []
        self.x = self.y = self.w = self.h = self.radius = self.bg = self.opa = self.color = self.align = 0
        self.flags, self.text, self.font, self.src, self.cb = CLICKABLE, "", 0, 0, None
        if parent:
            parent.kids.append(self)


class Watch:
    def __init__(self, f3x_path, nav):
        self.nav, self.pos, self.objs, self.allocs, self.motor = nav, 0, {}, {}, 0
        d = f3x.parse(open(f3x_path, "rb").read())
        img = bytearray(d["image"])
        for off in d["relocs"]:
            struct.pack_into("<I", img, off, struct.unpack_from("<I", img, off)[0] - 0x40000000 + IMAGE)
        self.mu = mu = uc.Uc(uc.UC_ARCH_ARM, uc.UC_MODE_THUMB | uc.UC_MODE_MCLASS)
        mu.mem_map(0x20000000, 0x800000)
        mu.mem_map(FW, 0x400000)
        mu.mem_write(FW, b"\x70\x47" * 0x200000)  # bx lr everywhere: a hook answers the call first
        mu.mem_write(IMAGE, bytes(img))
        for i in range(len(FONT_SIZES)):
            mu.mem_write(FONT_TABLE + 4 * i, struct.pack("<I", i + 1))
        mu.hook_add(uc.UC_HOOK_CODE, self.firmware, begin=FW, end=FW + 0x3FFFFF)
        self.heap = HEAP
        app = struct.unpack_from("<5I", img, d["app_off"])
        self.create, self.destroy = app[2], app[4]
        self.root = Obj(None, "box")
        self.root.w, self.root.h, self.root.opa = W, H, 255
        self.objs[1] = self.root
        self.state = self.call(self.create, 1)
        assert self.state, "create failed"

    def call(self, fn, *args):
        for r, v in zip((A.UC_ARM_REG_R0, A.UC_ARM_REG_R1), args):
            self.mu.reg_write(r, v)
        self.mu.reg_write(A.UC_ARM_REG_SP, STACK)
        self.mu.reg_write(A.UC_ARM_REG_LR, FW | 1)
        self.mu.emu_start(fn | 1, FW, count=200_000_000)
        assert self.mu.reg_read(A.UC_ARM_REG_PC) == FW, "runaway call"
        return self.mu.reg_read(A.UC_ARM_REG_R0)

    def cstr(self, p):
        b = bytearray()
        while (c := self.mu.mem_read(p + len(b), 1)[0]):
            b.append(c)
        return b.decode("utf-8")

    def firmware(self, mu, addr, size, _):
        if addr == FW:
            return
        a, b, c, d = (mu.reg_read(r) for r in (A.UC_ARM_REG_R0, A.UC_ARM_REG_R1, A.UC_ARM_REG_R2, A.UC_ARM_REG_R3))
        s = lambda v: v - (1 << 32) if v >> 31 else v
        o = self.objs.get(a)
        ret = 0
        if addr in (0x2C27CB84, 0x2C28DE90, 0x2C2905AC):
            n = Obj(o, {0x2C27CB84: "box", 0x2C28DE90: "label", 0x2C2905AC: "img"}[addr])
            ret = len(self.objs) + 1
            self.objs[ret] = n
        elif addr == 0x2C277B2C: o.w, o.h = s(b), s(c)
        elif addr == 0x2C277A5C: o.w = s(b)
        elif addr == 0x2C277A24: o.x, o.y = s(b), s(c)
        elif addr == 0x2C27CBB8: o.flags |= b
        elif addr == 0x2C27CC5C: o.flags &= ~b
        elif addr == 0x2C27D53C: o.bg = b
        elif addr == 0x2C27D55C: o.opa = b
        elif addr == 0x2C27D6F6: o.radius = b
        elif addr == 0x2C27D69A: o.color = b
        elif addr == 0x2C27D6C4: o.font = b
        elif addr == 0x2C27D6EC: o.align = b
        elif addr == 0x2C28E98C: o.text = self.cstr(b)
        elif addr == 0x2C29064C: o.src = b
        elif addr == 0x2C27D9CC: o.cb = (b, d)
        elif addr == 0x2C27D988: ret = CLICKED
        elif addr == 0x2C27AF24: ret = 1
        elif addr == 0x2C279336: ret = self.dir
        elif addr == 0x2C224F04: self.consumed = True
        elif addr == 0x2C27D980: ret = self.target
        elif addr == 0x2C27D994: ret = self.ud
        elif addr == 0x2C28A3F0:
            ret = self.timer = self.alloc(32)
            self.tick = a
            mu.mem_write(ret + 12, struct.pack("<I", c))
        elif addr == 0x2C0EB00C: ret = self.alloc(a)
        elif addr == 0x2C0EB018: self.allocs.pop(a)
        elif addr == 0x2C0C575C: self.pos = 0; ret = 3 if self.nav is not None else 0xFFFFFFFF
        elif addr == 0x2C142DCC:
            chunk = self.nav[self.pos:self.pos + c]
            mu.mem_write(b, chunk)
            self.pos += len(chunk)
            ret = len(chunk)
        elif addr == 0x2C0E6EF4: ret = 1
        elif addr == 0x2C1423F8: self.motor += 1
        elif addr not in (0x2C27D5AE, 0x2C27D500, 0x2C27D50A, 0x2C27D514, 0x2C27D51E, 0x2C2782A8, 0x2C28EB48,
                          0x2C0ED1F8, 0x2C224F2C, 0x2C224D60, 0x2C142C24, 0x2C28A448, 0x2C279240):
            raise SystemExit(f"firmware function {addr:#x} is not modelled")
        mu.reg_write(A.UC_ARM_REG_R0, ret)

    def alloc(self, n):
        p, self.heap = self.heap, (self.heap + n + 15) & ~7
        self.allocs[p] = n
        return p

    def ticks(self, n=2):
        for _ in range(n):
            self.call(self.tick, self.timer)

    def tap(self, x, y):
        def hit(o, ox, oy):
            ox, oy = ox + o.x, oy + o.y
            if o.flags & HIDDEN or not (ox <= x < ox + o.w and oy <= y < oy + o.h):
                return None
            for k in reversed(o.kids):
                if (r := hit(k, ox, oy)):
                    return r
            return o if o.flags & CLICKABLE and o.cb else None
        o = hit(self.root, 0, 0)
        if o:
            self.target, self.ud = next(i for i, v in self.objs.items() if v is o), o.cb[1]
            self.call(o.cb[0], 0)

    def swipe(self, direction):
        """1 left, 2 right, 4 up, 8 down. Returns True if the app used it."""
        self.dir, self.consumed, self.ud = direction, False, self.root.cb[1]
        self.call(self.root.cb[0], 0)
        return self.consumed

    def close(self):
        self.call(self.destroy, self.state)
        self.allocs.pop(self.timer)
        assert not self.allocs, "memory leak"


def rgb(c):
    return ((c >> 11) * 255 // 31, (c >> 5 & 63) * 255 // 63, (c & 31) * 255 // 31)


def roboto():
    for d in (os.environ.get("ROBOTO_DIR", ""), "/usr/share/fonts/truetype/roboto/unhinted/RobotoTTF"):
        if os.path.isfile(p := os.path.join(d, "Roboto-Medium.ttf")):
            return p
    raise SystemExit("Install fonts-roboto-unhinted or set ROBOTO_DIR")


def vi_font():
    sys.path.insert(0, os.path.join(TOOLKIT, "src", "assets"))
    import mkfont
    size = int(open(os.path.join(ROOT, "watch", "vi_font.h")).read().split("mkfont.py: ")[1].split(" px")[0])
    return ImageFont.truetype(gen_vi_font.pick_font(mkfont), size)


def wrap(text, font, width):
    lines, cur = [], ""
    for word in text.split(" "):
        t = f"{cur} {word}" if cur else word
        if cur and font.getlength(t) > width:
            lines.append(cur)
            cur = word
        else:
            cur = t
    return lines + [cur]


def screenshot(w, path):
    out = Image.new("RGB", (W, H))
    warnings = []

    def draw(o, ox, oy, clip):
        if o.flags & HIDDEN:
            return
        x, y = ox + o.x, oy + o.y
        layer, mask = Image.new("RGB", (W, H)), Image.new("L", (W, H))
        m = ImageDraw.Draw(mask)
        box = (x, y, x + o.w, y + o.h)
        if o.kind == "box" and o.opa:
            layer.paste(rgb(o.bg), (0, 0, W, H))
            m.rounded_rectangle((x, y, x + o.w - 1, y + o.h - 1), min(o.radius, o.w // 2, o.h // 2), fill=255)
        elif o.kind == "img" and o.src:
            hdr, _, data = struct.unpack("<3I", w.mu.mem_read(o.src, 12))
            iw, ih = hdr >> 10 & 2047, hdr >> 21
            box = (x, y, x + iw, y + ih)
            raw = bytes(w.mu.mem_read(data, 64 + ih * iw // 2))
            for j in range(ih):
                for i in range(iw):
                    v = raw[64 + (j * iw + i) // 2] >> (0 if i & 1 else 4) & 15
                    if 0 <= x + i < W and 0 <= y + j < H:
                        layer.putpixel((x + i, y + j), (raw[4 * v + 2], raw[4 * v + 1], raw[4 * v]))
                        mask.putpixel((x + i, y + j), raw[4 * v + 3])
        elif o.kind == "label" and o.text:
            builtin = 1 <= o.font <= len(FONT_SIZES)
            f = ImageFont.truetype(roboto(), FONT_SIZES[o.font - 1]) if builtin else vi_font()
            assert not builtin or o.text.isascii(), f"non-ASCII text {o.text!r} in an ASCII-only font"
            lh = round(f.size * 1.172) if builtin else sum(f.getmetrics())
            layer.paste(rgb(o.color), (0, 0, W, H))
            lines = wrap(o.text, f, o.w)
            box = (x, y, x + o.w, y + (o.h or lh * len(lines)))
            for i, t in enumerate(lines):
                tw = f.getlength(t)
                if tw > o.w or (i + 1) * lh > box[3] - y + 4 or not builtin and y + (i + 1) * lh > H:
                    warnings.append(f"text cut: {o.text!r}")
                m.text((x + (o.w - tw) / 2 if o.align == 2 else x, y + i * lh), t, font=f, fill=255)
        clip = (max(clip[0], box[0]), max(clip[1], box[1]), min(clip[2], box[2]), min(clip[3], box[3]))
        if clip[0] < clip[2] and clip[1] < clip[3]:
            out.paste(layer.crop(clip), clip[:2], mask.crop(clip))
        for k in o.kids:
            draw(k, x, y, clip)

    draw(w.root, 0, 0, (0, 0, W, H))
    glass = Image.new("L", (W, H))  # the panel's rounded corners
    ImageDraw.Draw(glass).rounded_rectangle((0, 0, W - 1, H - 1), 34, fill=255)
    Image.composite(out, Image.new("RGB", (W, H), (70, 70, 78)), glass).save(path)
    print(path, *sorted(set(warnings)), sep="\n  ")


def main():
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    os.makedirs(sys.argv[1], exist_ok=True)
    for f in sys.argv[2:]:
        w = Watch(os.path.join(ROOT, "build", "fit3nav.f3x"), open(f, "rb").read() if f != "none" else None)
        w.ticks()
        name = os.path.join(sys.argv[1], os.path.splitext(os.path.basename(f))[0])
        screenshot(w, name + ".png")
        assert not w.swipe(2), "the swipe that leaves the app must stay with the hub"
        if w.swipe(4):
            screenshot(w, name + "_wide.png")
            w.swipe(8)
        w.tap(W // 2, H // 3)
        assert not w.swipe(4), "no zoom on the cockpit"
        screenshot(w, name + "_tap.png")
        w.ticks(4)
        w.close()


if __name__ == "__main__":
    main()
