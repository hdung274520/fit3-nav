/* Street map block that may follow the 128-byte NavPacket in /user/nav.dat, and its rasterizer.
 * The phone sends roads already rotated (heading up) and clipped; the watch only strokes lines. */
#ifndef FIT3NAV_MAP_H
#define FIT3NAV_MAP_H

#define MAP_MAGIC    0x3150414du /* "MAP1" */
#define MAP_W        256
#define MAP_H        240
#define MAP_BODY_MAX 1780        /* 128 + 12 + 1780 = 1920: the whole file stays within one 2 KB NAND page */
#define MAP_BUF_BYTES (64 + MAP_H * (MAP_W / 2))
#define MAP_POS_X    128         /* where the rider is drawn */
#define MAP_POS_Y    168

typedef struct {
    u32 magic;
    u16 len; /* bytes used in body */
    u16 near; /* 1 = show the middle at 2x unless the user chose otherwise */
    u32 crc32; /* of body[0..len) */
    u8  body[MAP_BODY_MAX]; /* repeated: u8 class (1 minor, 2 medium, 3 major, 4 route), u8 n, n * (u8 x, u8 y) */
} MapBlock;

/* `size` = bytes actually read from the file. Returns 1 if every polyline is in bounds. */
H int map_valid(const MapBlock *m, u32 size) {
    if (size < 12u || m->magic != MAP_MAGIC || m->len > MAP_BODY_MAX || size != 12u + m->len) return 0;
    if (crc32_update(0, m->body, m->len) != m->crc32) return 0;
    u32 i = 0;
    while (i < m->len) {
        if (i + 2u > m->len) return 0;
        u32 cls = m->body[i], n = m->body[i + 1];
        if (cls < 1u || cls > 4u || n < 2u || i + 2u + 2u * n > m->len) return 0;
        i += 2u + 2u * n;
    }
    return 1;
}

/* Brighter palette entries win, so a road never erases a more important one. */
H void map_put(u8 *px, i32 x, i32 y, u8 v) {
    if (x < 0 || y < 0 || x >= MAP_W || y >= MAP_H) return;
    u8 *p = px + y * (MAP_W / 2) + (x >> 1);
    u32 sh = (x & 1) ? 0u : 4u;
    if (((*p >> sh) & 15u) < v) *p = (u8)((*p & ~(15u << sh)) | ((u32)v << sh));
}

/* Anti-aliased thick line; hw = half width in 1/256 px, base = first of the class's 3 coverage shades. */
H void map_line(u8 *px, i32 x0, i32 y0, i32 x1, i32 y1, i32 hw, u8 base) {
    i32 dx = x1 - x0, dy = y1 - y0;
    i32 ax = dx < 0 ? -dx : dx, ay = dy < 0 ? -dy : dy;
    int steep = ay > ax;
    i32 n = steep ? ay : ax, m = steep ? ax : ay;
    if (!n) return;
    i32 ext = hw * (8 * n + 3 * m) / (8 * n); /* hypot(n, m) / n, within 7 % */
    i32 slope = (steep ? dx : dy) * 65536 / n;
    i32 step = (steep ? dy : dx) < 0 ? -1 : 1;
    for (i32 i = 0; i <= n; i++) {
        i32 c = (steep ? x0 : y0) * 256 + 128 + slope * i / 256;
        i32 lo = c - ext, hi = c + ext, major = (steep ? y0 : x0) + step * i;
        for (i32 p = lo >> 8; p * 256 < hi; p++) {
            i32 a = p * 256 > lo ? p * 256 : lo, b = p * 256 + 256 < hi ? p * 256 + 256 : hi;
            i32 level = ((b - a) * 3 + 128) >> 8;
            if (level) map_put(px, steep ? p : major, steep ? major : p, (u8)(base + level - 1));
        }
    }
}

H void map_dot(u8 *px, i32 x, i32 y, i32 r, u8 v) {
    for (i32 j = -r; j <= r; j++)
        for (i32 i = -r; i <= r; i++)
            if (i * i + j * j <= r * r) map_put(px, x + i, y + j, v);
}

/* Block coordinate -> pixel; the 2x view keeps the rider where they are. */
H i32 map_at(u8 v, i32 centre, int near) { return near ? centre + (v - centre) * 2 : v; }

/* Draws a valid block into a 4-bit indexed LVGL image (64-byte BGRA palette + pixels). */
H void map_draw(const MapBlock *m, u8 *buf, int near) {
    static const u8 RGB[4][3] = { { 0x4a, 0x56, 0x66 }, { 0x7d, 0x8a, 0x9a }, { 0xc4, 0xcf, 0xda }, { 0x29, 0xb6, 0xf6 } };
    static const u16 HALF[4] = { 400, 600, 760, 1100 };
    u8 *px = buf + 64;
    fill8(buf, 0, MAP_BUF_BYTES);
    for (u32 k = 0; k < 16; k++) {
        u8 *e = buf + 4 * k;
        if (k >= 1 && k <= 12)
            for (u32 ch = 0; ch < 3; ch++) e[ch] = (u8)(RGB[(k - 1) / 3][2 - ch] * ((k - 1) % 3 + 1) / 3);
        if (k == 15) e[0] = e[1] = e[2] = 0xff;
        e[3] = 0xff;
    }
    for (u32 i = 0; i < m->len; i += 2u + 2u * m->body[i + 1]) {
        u32 c = m->body[i] - 1u, n = m->body[i + 1];
        const u8 *p = m->body + i + 2;
        u8 base = (u8)(1u + 3u * c);
        for (u32 k = 0; k < n; k++, p += 2) {
            i32 x = map_at(p[0], MAP_POS_X, near), y = map_at(p[1], MAP_POS_Y, near);
            map_dot(px, x, y, HALF[c] >> 8, (u8)(base + 2));
            if (k + 1 < n) map_line(px, x, y, map_at(p[2], MAP_POS_X, near), map_at(p[3], MAP_POS_Y, near), HALF[c], base);
        }
    }
    /* rider: white arrowhead with a black outline (entry 14 is black but outranks every road) */
    for (i32 pass = 0; pass < 2; pass++)
        for (i32 y = -17; y <= 14; y++)
            for (i32 x = -15; x <= 15; x++) {
                i32 a = x < 0 ? -x : x, g = pass ? 0 : 3;
                if (2 * a <= y + 14 + 2 * g && 12 * y <= 60 + 5 * a + 12 * g) map_put(px, MAP_POS_X + x, MAP_POS_Y + y, pass ? 15 : 14);
            }
}
#endif
