/* Freestanding Fit3Nav protocol & parsing helpers (no libc, no static mutable state). */
#ifndef FIT3NAV_PROTO_H
#define FIT3NAV_PROTO_H

#define NAV_MAGIC       0x3156414eu /* "NAV1" */
#define NAV_FLAG_ACTIVE (1u << 0)
#define NAV_FLAG_VIB    (1u << 1)
#define NAV_FLAG_URGENT (1u << 2)

#define NAV_DIST_MAX    24
#define NAV_ROAD_MAX    64
#define NAV_ETA_MAX     24

typedef struct {
    u32 magic;
    u32 seq;
    u8  arrow;
    u8  flags;
    u8  reserved[2];
    char dist[NAV_DIST_MAX];
    char road[NAV_ROAD_MAX];
    char eta[NAV_ETA_MAX];
    u32 crc32;
} NavPacket;

typedef struct {
    u32 seq;
    u8  arrow;
    u8  flags;
    u8  src; /* 0 = none, 1 = RAM bridge, 2 = RAM maps fallback, 3 = RFCOMM file */
    char dist[NAV_DIST_MAX];
    char road[NAV_ROAD_MAX];
    char eta[NAV_ETA_MAX];
} NavView;

H int nav_streq(const char *a, const char *b) {
    while (*a && *a == *b) { a++; b++; }
    return *a == 0 && *b == 0;
}

H int nav_starts(const char *s, const char *pfx) {
    while (*pfx) { if (*s++ != *pfx++) return 0; }
    return 1;
}

H char nav_lower(char c) { return (c >= 'A' && c <= 'Z') ? (char)(c + 32) : c; }

H int nav_contains_ci(const char *hay, const char *needle) {
    if (!*needle) return 1;
    for (; *hay; hay++) {
        const char *h = hay, *n = needle;
        while (*h && *n && nav_lower(*h) == nav_lower(*n)) { h++; n++; }
        if (!*n) return 1;
    }
    return 0;
}

H void nav_copy_ascii(char *dst, u32 cap, const char *src, char stop) {
    u32 i = 0;
    while (i + 1 < cap && *src && *src != stop) {
        u8 c = (u8)*src++;
        dst[i++] = (c >= 32 && c < 127) ? (char)c : ' ';
    }
    dst[i] = 0;
}

/* Copy UTF-8 string safely without splitting multi-byte sequences at buffer boundary. */
H void nav_copy_utf8(char *dst, u32 cap, const char *src, char stop) {
    if (!cap) return;
    u32 i = 0;
    while (i + 1 < cap && *src && *src != stop) {
        u8 c = (u8)*src;
        if (c < 0x80u) {
            dst[i++] = (c >= 32u && c < 127u) ? (char)c : ' ';
            src++;
        } else {
            u32 seq_len = (c & 0xe0u) == 0xc0u ? 2u : (c & 0xf0u) == 0xe0u ? 3u : (c & 0xf8u) == 0xf0u ? 4u : 1u;
            if (seq_len == 1u) { src++; continue; } /* stray continuation/invalid byte */
            u32 ok = 1;
            for (u32 k = 1; k < seq_len; k++) {
                if (((u8)src[k] & 0xc0u) != 0x80u) { ok = 0; break; }
            }
            if (!ok) { src++; continue; }
            if (i + seq_len >= cap) break; /* would truncate mid-codepoint */
            for (u32 k = 0; k < seq_len; k++) dst[i++] = *src++;
        }
    }
    dst[i] = 0;
}

H const char *nav_parse_u32(const char *p, u32 *out, int *ok) {
    u32 v = 0;
    int any = 0;
    while (*p >= '0' && *p <= '9') {
        v = v * 10u + (u32)(*p - '0');
        p++;
        any = 1;
    }
    *out = v;
    if (ok) *ok = any;
    return p;
}

H u8 nav_infer_arrow_ascii(const char *txt) {
    if (nav_contains_ci(txt, "u-turn") || nav_contains_ci(txt, "quay dau")) return 8;
    if (nav_contains_ci(txt, "roundabout") || nav_contains_ci(txt, "vong xuyen") || nav_contains_ci(txt, "bung binh")) return 10;
    if (nav_contains_ci(txt, "arrive") || nav_contains_ci(txt, "destination") || nav_contains_ci(txt, "da den")) return 11;
    if (nav_contains_ci(txt, "sharp left") || nav_contains_ci(txt, "ngoat trai")) return 6;
    if (nav_contains_ci(txt, "sharp right") || nav_contains_ci(txt, "ngoat phai")) return 7;
    if (nav_contains_ci(txt, "slight left") || nav_contains_ci(txt, "keep left") || nav_contains_ci(txt, "chech trai")) return 4;
    if (nav_contains_ci(txt, "slight right") || nav_contains_ci(txt, "keep right") || nav_contains_ci(txt, "chech phai")) return 5;
    if (nav_contains_ci(txt, "left") || nav_contains_ci(txt, "trai")) return 2;
    if (nav_contains_ci(txt, "right") || nav_contains_ci(txt, "phai")) return 3;
    return 1;
}

/* Parse bridged notification:
 * title = "F3N:<arrow>:<flags>:<seq>|<dist>"
 * text  = "<road>|<eta>" (eta optional)
 * Returns 1 if valid. */
H int nav_parse_bridge(const char *title, const char *text, NavView *out) {
    if (!nav_starts(title, "F3N:")) return 0;
    const char *p = title + 4;
    u32 arrow = 0, flags = 0, seq = 0;
    int ok = 0;
    p = nav_parse_u32(p, &arrow, &ok); if (!ok || *p != ':') return 0; p++;
    p = nav_parse_u32(p, &flags, &ok); if (!ok || *p != ':') return 0; p++;
    p = nav_parse_u32(p, &seq, &ok);   if (!ok || *p != '|') return 0; p++;

    fill8(out, 0, sizeof *out);
    out->seq = seq;
    out->arrow = (u8)(arrow < 12u ? arrow : 0u);
    out->flags = (u8)flags;
    out->src = 1;
    nav_copy_ascii(out->dist, NAV_DIST_MAX, p, 0);

    const char *bar = text;
    while (*bar && *bar != '|') bar++;
    nav_copy_utf8(out->road, NAV_ROAD_MAX, text, '|');
    if (*bar == '|') nav_copy_utf8(out->eta, NAV_ETA_MAX, bar + 1, 0);
    return 1;
}

/* Fallback parser for raw Google Maps notification directly from Fit3 RAM notice table. */
H int nav_parse_maps_raw(u32 notice_seq, const char *title, const char *text, NavView *out) {
    if (!title[0] && !text[0]) return 0;
    fill8(out, 0, sizeof *out);
    out->seq = notice_seq;
    out->flags = NAV_FLAG_ACTIVE;
    out->src = 2;
    nav_copy_ascii(out->dist, NAV_DIST_MAX, title, 0);
    nav_copy_utf8(out->road, NAV_ROAD_MAX, text, 0);
    out->arrow = nav_infer_arrow_ascii(out->road[0] ? out->road : out->dist);
    return 1;
}

/* Validate and decode 128-byte RFCOMM /user/nav.dat packet. Returns 1 if CRC & magic ok. */
H int nav_parse_packet(const NavPacket *pkt, NavView *out) {
    if (pkt->magic != NAV_MAGIC) return 0;
    u32 want = crc32_update(0, (const u8 *)pkt, (u32)(sizeof(NavPacket) - 4));
    if (want != pkt->crc32) return 0;
    fill8(out, 0, sizeof *out);
    out->seq = pkt->seq;
    out->arrow = (u8)(pkt->arrow < 12u ? pkt->arrow : 0u);
    out->flags = pkt->flags;
    out->src = 3;
    nav_copy_ascii(out->dist, NAV_DIST_MAX, pkt->dist, 0);
    nav_copy_utf8(out->road, NAV_ROAD_MAX, pkt->road, 0);
    nav_copy_utf8(out->eta, NAV_ETA_MAX, pkt->eta, 0);
    return 1;
}

#endif
