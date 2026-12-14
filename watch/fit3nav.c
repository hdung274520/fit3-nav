/* Fit3Nav v2.1: Automotive OLED Cockpit (.f3x) with full Vietnamese UTF-8 font support.
 *
 * Dual-transport receiver:
 *   1. RFCOMM Ch.29 (/user/nav.dat): reads 128-byte CRC-checked packet pushed by Fit3Nav Bridge.
 *   2. RAM Notice Table (0x2c0ed1f8): optional fallback for F3N: bridge or raw Google Maps notices.
 *
 * Tap the hero arrow card to toggle AWAKE (keep screen on) / AUTO. Swipe right to exit.
 */
#include "ui.h"
#include "nav_arrows.h"
#include "nav_proto.h"

#if defined(__has_include)
#if __has_include("vi_font.h")
#include "vi_font.h"
#define FT_VI (&FONT_VI)
#endif
#endif
#ifndef FT_VI
#define FT_VI ROBOTO_MEDIUM(8) /* 24 px ASCII fallback when building without generated vi_font.h */
#endif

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

#define FT_DIST    ROBOTO_MEDIUM(1)  /* 48 px ASCII */
#define FT_DIST_MD ROBOTO_MEDIUM(4)  /* 36 px ASCII */
#define FT_ROAD    ROBOTO_MEDIUM(6)  /* 30 px ASCII */
#define FT_TINY    ROBOTO_MEDIUM(10) /* 20 px ASCII */

/* High-contrast OLED Cockpit palette (RGB565) */
#define C_SURFACE    0x10a3 /* #12161C */
#define C_SURFACE_2  0x18e4 /* #161B22 */
#define C_BORDER_OFF 0x2146 /* #242A33 */
#define C_PILL_OK    0x09e5 /* #0A3D28 */
#define C_PILL_WARN  0x3940 /* #3D2800 */
#define C_PILL_INFO  0x0a2e /* #0C4270 */
#define C_GREEN      0x072e /* #00E676 */
#define C_AMBER      0xfde0 /* #FFC107 */
#define C_CYAN       0x2dbf /* #29B6F6 */
#define C_SLATE      0x9d36 /* #9BA7B4 */

#define ARROW_BUF_BYTES (64 + NAV_ARROW_H * (NAV_ARROW_W / 2))

typedef struct {
    lv_obj_t *p_src, *p_awake, *l_src, *l_awake;
    lv_obj_t *card_outer, *card_inner, *img, *l_hint;
    lv_obj_t *l_dist, *road_box, *l_road, *l_eta;
    lv_timer_t *timer;
    Icon arrow_dsc;
    u8 arrow_buf[ARROW_BUF_BYTES];
    u8 rec[0x600];
    NavView cur;
    u32 last_ram_seq, last_file_seq, ticks;
    u8 awake, last_arrow, last_tone, has_data, ram_miss, dist_small;
    char c_src[TXT_MAX], c_awake[TXT_MAX], c_hint[TXT_MAX];
    char c_dist[NAV_DIST_MAX], c_road[NAV_ROAD_MAX], c_eta[NAV_ETA_MAX];
} NavApp;

static const char *const ARROW_HINTS[NAV_ARROW_COUNT] = {
    "READY",
    "GO STRAIGHT",
    "TURN LEFT",
    "TURN RIGHT",
    "SLIGHT LEFT",
    "SLIGHT RIGHT",
    "SHARP LEFT",
    "SHARP RIGHT",
    "U-TURN LEFT",
    "U-TURN RIGHT",
    "ROUNDABOUT",
    "ARRIVED"
};

static u32 nav_strlen(const char *s) { u32 n = 0; while (s[n]) n++; return n; }

static u8 rev8(u8 b) {
    b = (u8)(((b & 0xf0u) >> 4) | ((b & 0x0fu) << 4));
    b = (u8)(((b & 0xccu) >> 2) | ((b & 0x33u) << 2));
    return (u8)(((b & 0xaau) >> 1) | ((b & 0x55u) << 1));
}

static void set_str(lv_obj_t *lab, char *cache, u32 cap, const char *s) {
    u32 i = 0;
    while (i + 1 < cap && s[i] && cache[i] == s[i]) i++;
    if (cache[i] == s[i] && (i + 1 == cap || !s[i])) return;
    for (i = 0; i + 1 < cap && s[i]; i++) cache[i] = s[i];
    cache[i] = 0;
    lv_label_set_text(lab, cache);
}

/* Unpack 1-bit 96x96 arrow (mirroring horizontally when needed) into 4-bit indexed buffer. */
static void nav_draw_arrow(NavApp *s, u8 arrow, u8 tone) {
    if (arrow >= NAV_ARROW_COUNT) arrow = ARR_NONE;
    if (s->last_arrow == arrow && s->last_tone == tone) return;
    s->last_arrow = arrow;
    s->last_tone = tone;

    fill8(s->arrow_buf, 0, 64);
    u8 r = 0x00, g = 0xe6, b = 0x76;
    if (tone == 0) { r = 0x6b; g = 0x77; b = 0x85; }
    else if (tone == 2) { r = 0xff; g = 0xc1; b = 0x07; }
    else if (tone == 3) { r = 0x29; g = 0xb6; b = 0xf6; }
    s->arrow_buf[4] = b; s->arrow_buf[5] = g; s->arrow_buf[6] = r; s->arrow_buf[7] = 0xff;

    const u8 base = NAV_ARROW_MAP[arrow][0];
    const u8 flip = NAV_ARROW_MAP[arrow][1];
    const u8 *src = NAV_ARROWS[base];
    u8 *dst = s->arrow_buf + 64;

    for (u32 y = 0; y < NAV_ARROW_H; y++) {
        const u8 *row = src + y * NAV_ARROW_STRIDE;
        for (u32 col = 0; col < NAV_ARROW_STRIDE; col++) {
            u8 bits = flip ? rev8(row[NAV_ARROW_STRIDE - 1u - col]) : row[col];
            dst[0] = (u8)(((bits & 0x80u) ? 0x10u : 0u) | ((bits & 0x40u) ? 0x01u : 0u));
            dst[1] = (u8)(((bits & 0x20u) ? 0x10u : 0u) | ((bits & 0x10u) ? 0x01u : 0u));
            dst[2] = (u8)(((bits & 0x08u) ? 0x10u : 0u) | ((bits & 0x04u) ? 0x01u : 0u));
            dst[3] = (u8)(((bits & 0x02u) ? 0x10u : 0u) | ((bits & 0x01u) ? 0x01u : 0u));
            dst += 4;
        }
    }
    lv_img_set_src(s->img, &s->arrow_dsc);
    lv_obj_invalidate(s->img);
}

static void nav_render(NavApp *s) {
    u8 active = s->has_data && (s->cur.flags & NAV_FLAG_ACTIVE);
    u8 arrow = active ? s->cur.arrow : ARR_NONE;
    u8 tone = 0;
    u16 accent = C_BORDER_OFF;
    u16 dist_col = C_SLATE;

    if (active) {
        if (arrow == ARR_ARRIVE || arrow == ARR_ROUNDABOUT) {
            tone = 3; accent = C_CYAN; dist_col = C_CYAN;
        } else if (s->cur.flags & NAV_FLAG_URGENT) {
            tone = 2; accent = C_AMBER; dist_col = C_AMBER;
        } else {
            tone = 1; accent = C_GREEN; dist_col = C_WHITE;
        }
    }

    nav_draw_arrow(s, arrow, tone);
    set_bg_color(s->card_outer, accent);
    set_text_color(s->l_hint, active ? accent : C_SLATE);
    set_str(s->l_hint, s->c_hint, TXT_MAX, active ? ARROW_HINTS[arrow] : "READY");

    const char *src_txt = !phone_linked() ? "NO BT"
                        : !active ? "WAIT"
                        : s->cur.src == 3 ? "SPP"
                        : s->cur.src == 2 ? "MAPS"
                        : "BRIDGE";
    set_bg_color(s->p_src, active ? (tone == 2 ? C_PILL_WARN : tone == 3 ? C_PILL_INFO : C_PILL_OK) : C_SURFACE_2);
    set_text_color(s->l_src, active ? accent : C_SLATE);
    set_str(s->l_src, s->c_src, TXT_MAX, src_txt);

    set_bg_color(s->p_awake, s->awake ? C_PILL_WARN : C_SURFACE_2);
    set_text_color(s->l_awake, s->awake ? C_AMBER : C_SLATE);
    set_str(s->l_awake, s->c_awake, TXT_MAX, s->awake ? "AWAKE" : "AUTO");

    const char *dist_str = active && s->cur.dist[0] ? s->cur.dist : "--";
    u32 dlen = nav_strlen(dist_str);
    u8 want_tier = dlen > 12u ? 2u : dlen > 8u ? 1u : 0u;
    if (want_tier != s->dist_small) {
        s->dist_small = want_tier;
        set_text_font(s->l_dist, want_tier == 2u ? FT_ROAD : want_tier == 1u ? FT_DIST_MD : FT_DIST);
        lv_obj_set_pos(s->l_dist, 4, want_tier == 2u ? 206 : want_tier == 1u ? 202 : 194);
    }
    set_text_color(s->l_dist, dist_col);
    set_str(s->l_dist, s->c_dist, NAV_DIST_MAX, dist_str);

    const char *road_str = active ? s->cur.road : "Mở Google Maps";
    set_text_color(s->l_road, active ? C_WHITE : C_SLATE);
    set_str(s->l_road, s->c_road, NAV_ROAD_MAX, road_str);

    const char *eta_str = active ? s->cur.eta : "Chạm icon: giữ sáng";
    set_str(s->l_eta, s->c_eta, NAV_ETA_MAX, eta_str);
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

static int nav_poll_ram(NavApp *s, NavView *out) {
    int found_bridge = 0, found_maps = 0;
    u32 best_b_seq = 0, best_m_seq = 0;
    NavView best_b, best_m;

    for (u32 g = 0; g < 64u; g++) {
        u8 cnt = 0;
        fill8(s->rec, 0, sizeof s->rec);
        fetch_notice(s->rec, g, 0, &cnt);
        if (!cnt) continue;
        if (cnt > 1) {
            fill8(s->rec, 0, sizeof s->rec);
            fetch_notice(s->rec, g, (u32)(cnt - 1u), &cnt);
        }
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
    if (found_bridge) { mcopy(out, &best_b, sizeof best_b); return 1; }
    if (found_maps) { mcopy(out, &best_m, sizeof best_m); return 1; }
    return 0;
}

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
    if ((s->ticks & 1u) == 0 && nav_poll_file(&v) && (v.seq != s->last_file_seq || !s->has_data)) {
        s->last_file_seq = v.seq;
        nav_apply(s, &v);
        return;
    }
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

    s->p_src = mk_box(root, 4, 6, 86, 26, 100, C_SURFACE_2);
    s->l_src = mk_text(s->p_src, 0, 2, 86, FT_TINY, C_SLATE, ALIGN_CENTER, "WAIT");
    lv_obj_clear_flag(s->p_src, FL_CLICKABLE);
    lv_obj_clear_flag(s->l_src, FL_CLICKABLE);

    s->p_awake = mk_box(root, 166, 6, 86, 26, 100, C_PILL_WARN);
    s->l_awake = mk_text(s->p_awake, 0, 2, 86, FT_TINY, C_AMBER, ALIGN_CENTER, "AWAKE");
    lv_obj_add_event_cb(s->p_awake, nav_click, 0, s);
    lv_obj_clear_flag(s->l_awake, FL_CLICKABLE);

    s->card_outer = mk_box(root, 2, 38, 252, 150, 28, C_BORDER_OFF);
    lv_obj_add_event_cb(s->card_outer, nav_click, 0, s);
    s->card_inner = mk_box(s->card_outer, 4, 4, 244, 142, 24, C_SURFACE);
    lv_obj_clear_flag(s->card_inner, FL_CLICKABLE);

    s->img = lv_img_create(s->card_inner);
    lv_obj_set_pos(s->img, (244 - NAV_ARROW_W) / 2, 14);
    lv_obj_clear_flag(s->img, FL_CLICKABLE);

    s->l_hint = mk_text(s->card_inner, 8, 114, 228, FT_TINY, C_SLATE, ALIGN_CENTER, "READY");
    lv_obj_clear_flag(s->l_hint, FL_CLICKABLE);

    s->l_dist = mk_text(root, 4, 194, 248, FT_DIST, C_WHITE, ALIGN_CENTER, "--");

    s->road_box = mk_box(root, 4, 254, 248, 102, 20, C_SURFACE_2);
    lv_obj_clear_flag(s->road_box, FL_CLICKABLE);
    s->l_road = mk_text(s->road_box, 8, 10, 232, FT_VI, C_SLATE, ALIGN_CENTER, "Mở Google Maps");
    lv_obj_set_size(s->l_road, 232, 82);
    lv_label_set_long_mode(s->l_road, 0);
    lv_obj_clear_flag(s->l_road, FL_CLICKABLE);

    s->l_eta = mk_text(root, 8, 364, 240, FT_VI, C_SLATE, ALIGN_CENTER, "Chạm icon: giữ sáng");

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
