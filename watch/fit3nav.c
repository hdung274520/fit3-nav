/* Fit3Nav: native C/LVGL navigation display (.f3x) for Samsung Galaxy Fit3 (SM-R390, R390XXU0AZA3).
 *
 * Dual-transport receiver:
 *   1. Notification Bridge (default): polls Fit3 RAM notice table (0x2c0ed1f8) for "com.fit3nav.bridge"
 *      (falls back to raw "com.google.android.apps.maps"). Zero NAND writes, works alongside Galaxy Wearable.
 *   2. RFCOMM File (optional): reads 128-byte CRC-checked /user/nav.dat pushed via RFCOMM channel 29.
 *
 * Tap the arrow card to toggle Keep-Screen-On while riding. Swipe right to exit.
 */
#include "ui.h"
#include "nav_arrows.h"
#include "nav_proto.h"

#define NAV_FILE_PATH   "/user/nav.dat"
#define NAV_PKG_BRIDGE  "com.fit3nav.bridge"
#define NAV_PKG_MAPS    "com.google.android.apps.maps"

/* Extra verified firmware addresses for R390XXU0AZA3 (fit3-toolkit docs/symbols.csv & docs/details.md) */
#define lv_obj_invalidate(o)          F(0x2c2782a8, void, (lv_obj_t *))(o)
#define lv_label_set_long_mode(o, m)  F(0x2c28eb48, void, (lv_obj_t *, u32))(o, m)
#define fetch_notice(buf, g, i, cnt)  F(0x2c0ed1f8, void, (void *, u32, u32, u32, void *))(buf, 1, g, i, cnt)
#define phone_linked()                F(0x2c0e6ef4, u32, (void))()
#define keep_screen_ping()            F(0x2c224f2c, void, (void))()
#define keep_screen_lock(en)          F(0x2c224d60, void, (u32))(en)

#define FT_DIST  ROBOTO_MEDIUM(1)  /* 48 px ASCII (digits + letters: "150 m", "1.2 km") */
#define FT_DIST_MD ROBOTO_MEDIUM(4) /* 36 px ASCII fallback for longer distance strings */
#define FT_ROAD  ROBOTO_MEDIUM(6)  /* 30 px ASCII */
#define FT_TINY  ROBOTO_MEDIUM(10) /* 20 px ASCII */

#define C_GREEN  0x072e            /* #00E676 */
#define C_AMBER  0xfde0            /* #FFC107 */
#define C_CYAN   0x2dbf            /* #29B6F6 */

#define ARROW_BUF_BYTES (64 + NAV_ARROW_H * (NAV_ARROW_W / 2))

typedef struct {
    lv_obj_t *card, *img, *l_src, *l_awake, *l_dist, *l_road, *l_eta;
    lv_timer_t *timer;
    Icon arrow_dsc;
    u8 arrow_buf[ARROW_BUF_BYTES]; /* 64-byte BGRA palette + 96x96 4-bit indexed pixels */
    u8 rec[0x600];                 /* firmware notice record buffer (0x568 bytes + margin) */
    NavView cur;
    u32 last_ram_seq, last_file_seq, ticks;
    u8 awake, last_arrow, last_tone, has_data, ram_miss, ram_groups, dist_small;
    char c_src[TXT_MAX], c_awake[TXT_MAX], c_dist[NAV_DIST_MAX], c_road[NAV_ROAD_MAX], c_eta[NAV_ETA_MAX];
} NavApp;

static u32 nav_strlen(const char *s) { u32 n = 0; while (s[n]) n++; return n; }

static void set_str(lv_obj_t *lab, char *cache, u32 cap, const char *s) {
    u32 i = 0;
    while (i + 1 < cap && s[i] && cache[i] == s[i]) i++;
    if (cache[i] == s[i] && (i + 1 == cap || !s[i])) return;
    for (i = 0; i + 1 < cap && s[i]; i++) cache[i] = s[i];
    cache[i] = 0;
    lv_label_set_text(lab, cache);
}

/* Unpack 1-bit 96x96 arrow into LV_IMG_CF_INDEXED_4BIT buffer with dynamic accent color. */
static void nav_draw_arrow(NavApp *s, u8 arrow, u8 tone) {
    if (arrow >= NAV_ARROW_COUNT) arrow = ARR_NONE;
    if (s->last_arrow == arrow && s->last_tone == tone) return;
    s->last_arrow = arrow;
    s->last_tone = tone;

    fill8(s->arrow_buf, 0, 64);
    /* Palette entry 1 in [B, G, R, A] */
    u8 r = 0x00, g = 0xe6, b = 0x76; /* emerald green */
    if (tone == 0) { r = 0x8a; g = 0x96; b = 0xa0; }      /* idle gray */
    else if (tone == 2) { r = 0xff; g = 0xc1; b = 0x07; } /* urgent amber (<100m) */
    else if (tone == 3) { r = 0x29; g = 0xb6; b = 0xf6; } /* arrive / roundabout cyan */
    s->arrow_buf[4] = b; s->arrow_buf[5] = g; s->arrow_buf[6] = r; s->arrow_buf[7] = 0xff;

    const u8 *src = NAV_ARROWS[arrow];
    u8 *dst = s->arrow_buf + 64;
    for (u32 i = 0; i < NAV_ARROW_BYTES; i++) {
        u8 bits = src[i];
        /* 8 source bits -> 4 destination bytes (2 nibbles/byte, left pixel in high nibble) */
        dst[0] = (u8)(((bits & 0x80u) ? 0x10u : 0u) | ((bits & 0x40u) ? 0x01u : 0u));
        dst[1] = (u8)(((bits & 0x20u) ? 0x10u : 0u) | ((bits & 0x10u) ? 0x01u : 0u));
        dst[2] = (u8)(((bits & 0x08u) ? 0x10u : 0u) | ((bits & 0x04u) ? 0x01u : 0u));
        dst[3] = (u8)(((bits & 0x02u) ? 0x10u : 0u) | ((bits & 0x01u) ? 0x01u : 0u));
        dst += 4;
    }
    lv_img_set_src(s->img, &s->arrow_dsc);
    lv_obj_invalidate(s->img);
}

static void nav_render(NavApp *s) {
    u8 active = s->has_data && (s->cur.flags & NAV_FLAG_ACTIVE);
    u8 tone = 0;
    u16 dist_col = C_MUTED;
    if (active) {
        if (s->cur.arrow == ARR_ARRIVE || s->cur.arrow == ARR_ROUNDABOUT) { tone = 3; dist_col = C_CYAN; }
        else if (s->cur.flags & NAV_FLAG_URGENT) { tone = 2; dist_col = C_AMBER; }
        else { tone = 1; dist_col = C_WHITE; }
    }
    nav_draw_arrow(s, active ? s->cur.arrow : ARR_NONE, tone);

    char wait_buf[16];
    const char *src_txt;
    if (!phone_linked()) src_txt = "NO BT";
    else if (!active) {
        char *p = put(wait_buf, "WAIT ");
        putn(p, s->ram_groups, 1);
        src_txt = wait_buf;
    } else {
        src_txt = s->cur.src == 3 ? "SPP" : s->cur.src == 2 ? "MAPS" : "BRIDGE";
    }
    set_str(s->l_src, s->c_src, TXT_MAX, src_txt);
    set_text_color(s->l_src, active ? C_GREEN : C_MUTED);

    set_str(s->l_awake, s->c_awake, TXT_MAX, s->awake ? "AWAKE" : "AUTO");
    set_text_color(s->l_awake, s->awake ? C_AMBER : C_MUTED);

    const char *dist_str = active && s->cur.dist[0] ? s->cur.dist : "--";
    u8 want_small = nav_strlen(dist_str) > 8u ? 1u : 0u;
    if (want_small != s->dist_small) {
        s->dist_small = want_small;
        set_text_font(s->l_dist, want_small ? FT_DIST_MD : FT_DIST);
        lv_obj_set_pos(s->l_dist, 4, want_small ? 200 : 192);
    }
    set_text_color(s->l_dist, dist_col);
    set_str(s->l_dist, s->c_dist, NAV_DIST_MAX, dist_str);
    set_str(s->l_road, s->c_road, NAV_ROAD_MAX,
            active ? s->cur.road : "Open Google Maps");
    set_str(s->l_eta, s->c_eta, NAV_ETA_MAX,
            active ? s->cur.eta : "Tap icon: keep on");
}

static void nav_apply(NavApp *s, const NavView *v) {
    u8 prev_arrow = s->cur.arrow;
    u8 prev_active = s->has_data && (s->cur.flags & NAV_FLAG_ACTIVE);
    mcopy(&s->cur, v, sizeof(NavView));
    s->has_data = 1;

    if (v->flags & NAV_FLAG_ACTIVE) {
        if (v->arrow == ARR_ARRIVE && prev_arrow != ARR_ARRIVE) motor_once(4, 1);
        else if (!prev_active || v->arrow != prev_arrow || (v->flags & NAV_FLAG_VIB)) motor_once(1, 1);
    }
    nav_render(s);
}

/* Scan Fit3 RAM notice groups 0..63 (pure RAM read, zero flash writes). */
static int nav_poll_ram(NavApp *s, NavView *out) {
    int found_bridge = 0, found_maps = 0;
    u32 best_b_seq = 0, best_m_seq = 0;
    NavView best_b, best_m;
    u8 groups = 0;

    for (u32 g = 0; g < 64u; g++) {
        u8 cnt = 0;
        fill8(s->rec, 0, sizeof s->rec);
        fetch_notice(s->rec, g, 0, &cnt);
        if (!cnt) continue;
        groups++;
        if (cnt > 1) {
            fill8(s->rec, 0, sizeof s->rec);
            fetch_notice(s->rec, g, (u32)(cnt - 1u), &cnt);
        }
        /* Ensure safe NUL termination inside record bounds */
        s->rec[0x259] = 0;
        s->rec[0x47b] = 0;
        s->rec[0x567] = 0;

        const char *pkg = (const char *)(s->rec + 0x524);
        const char *title = (const char *)(s->rec + 0x1b8);
        const char *text = (const char *)(s->rec + 0x25a);
        u32 nseq = *(const u32 *)(s->rec + 0x124);

        NavView tmp;
        if (nav_starts(title, "F3N:") && nav_parse_bridge(title, text, &tmp)) {
            if (!found_bridge || tmp.seq >= best_b_seq) {
                best_b_seq = tmp.seq; mcopy(&best_b, &tmp, sizeof tmp); found_bridge = 1;
            }
        } else if (!found_bridge && nav_streq(pkg, NAV_PKG_MAPS)) {
            if (nav_parse_maps_raw(nseq, title, text, &tmp) && (!found_maps || nseq >= best_m_seq)) {
                best_m_seq = nseq; mcopy(&best_m, &tmp, sizeof tmp); found_maps = 1;
            }
        }
    }
    s->ram_groups = groups;
    if (found_bridge) { mcopy(out, &best_b, sizeof best_b); return 1; }
    if (found_maps) { mcopy(out, &best_m, sizeof best_m); return 1; }
    return 0;
}

/* Poll optional RFCOMM-written /user/nav.dat (read only). */
static int nav_poll_file(NavView *out) {
    NavPacket pkt;
    if (!blob_load(NAV_FILE_PATH, &pkt, sizeof pkt)) return 0;
    return nav_parse_packet(&pkt, out);
}

static void nav_tick(lv_timer_t *t) {
    NavApp *s = (NavApp *)timer_user_data(t);
    s->ticks++;
    if (s->awake) keep_screen_ping();

    NavView v;
    if (nav_poll_ram(s, &v)) {
        s->ram_miss = 0;
        if (v.seq != s->last_ram_seq || !s->has_data) {
            s->last_ram_seq = v.seq;
            nav_apply(s, &v);
            return;
        }
    } else if (s->has_data && (s->cur.src == 1 || s->cur.src == 2) && (s->cur.flags & NAV_FLAG_ACTIVE)) {
        if (++s->ram_miss >= 6) { s->cur.flags &= (u8)~NAV_FLAG_ACTIVE; nav_render(s); }
    }
    /* Read optional /user/nav.dat every 1 s (every 2nd tick) to stay gentle on NAND */
    if ((s->ticks & 1u) == 0 && nav_poll_file(&v) && v.seq != s->last_file_seq) {
        s->last_file_seq = v.seq;
        nav_apply(s, &v);
        return;
    }
    if ((s->ticks & 3u) == 0) nav_render(s);
}

static void nav_click(lv_event_t *e) {
    NavApp *s = (NavApp *)lv_event_get_user_data(e);
    if (lv_event_get_code(e) != EV_CLICKED) return;
    s->awake = (u8)!s->awake;
    keep_screen_lock(s->awake);
    motor_once(1, 1);
    nav_render(s);
}

static void *nav_create(lv_obj_t *root) {
    NavApp *s = (NavApp *)app_malloc(sizeof(NavApp));
    if (!s) return 0;
    fill8(s, 0, sizeof(NavApp));
    s->awake = 1;
    s->last_arrow = 0xff;
    s->last_tone = 0xff;
    s->dist_small = 0xff;
    keep_screen_lock(1);

    s->arrow_dsc.hdr = ICON_HDR_I4(NAV_ARROW_W, NAV_ARROW_H);
    s->arrow_dsc.data_size = ARROW_BUF_BYTES;
    s->arrow_dsc.data = s->arrow_buf;

    /* Status bar */
    s->l_src = mk_text(root, 12, 8, 116, FT_TINY, C_MUTED, ALIGN_LEFT, "WAIT");
    s->l_awake = mk_text(root, 128, 8, 116, FT_TINY, C_AMBER, 3, "AWAKE"); /* 3 = LV_TEXT_ALIGN_RIGHT */

    /* Giant arrow card (tap to toggle keep-screen-on) */
    s->card = mk_box(root, 1, 38, 254, 148, 26, C_CARD);
    lv_obj_add_event_cb(s->card, nav_click, 0, s);
    s->img = lv_img_create(s->card);
    lv_obj_set_pos(s->img, (254 - NAV_ARROW_W) / 2, (148 - NAV_ARROW_H) / 2);

    /* Distance (48 px Roboto Medium ASCII) */
    s->l_dist = mk_text(root, 4, 194, 248, FT_DIST, C_WHITE, ALIGN_CENTER, "--");

    /* Road / instruction (30 px, wrap inside fixed bounds above ETA) */
    s->l_road = mk_text(root, 8, 256, 240, FT_ROAD, C_WHITE, ALIGN_CENTER, "Open Google Maps");
    lv_obj_set_size(s->l_road, 240, 100);
    lv_label_set_long_mode(s->l_road, 0); /* LV_LABEL_LONG_WRAP */

    /* ETA / footer (20 px muted) */
    s->l_eta = mk_text(root, 8, 362, 240, FT_TINY, C_MUTED, ALIGN_CENTER, "Tap icon: keep on");

    nav_render(s);
    s->timer = lv_timer_create(nav_tick, 500, s);
    return s;
}

static int nav_back(void *st) { (void)st; return 0; }

static void nav_destroy(void *st) {
    NavApp *s = (NavApp *)st;
    if (s->timer) lv_timer_del(s->timer);
    s->timer = 0;
    keep_screen_lock(0);
    app_free(s);
}

APP_EXPORT(fit3nav, "Fit3Nav", 0, nav_create, nav_back, nav_destroy)
