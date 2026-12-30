/* Host unit tests for Fit3Nav protocol parser, CRC-32, UTF-8 copying, arrow mirror table, and struct layout. */
#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

typedef uint32_t u32;
typedef uint16_t u16;
typedef uint8_t  u8;
typedef int32_t  i32;
#define H static __attribute__((unused))

H void fill8(void *d, u8 v, u32 n) { u8 *a = (u8 *)d; while (n--) *a++ = v; }
H u32 crc32_update(u32 c, const u8 *p, u32 n) {
    c = ~c;
    while (n--) { c ^= *p++; for (int k = 0; k < 8; k++) c = (c >> 1) ^ (0xedb88320u & (u32)-(i32)(c & 1)); }
    return ~c;
}

#include "nav_arrows.h"
#include "nav_proto.h"
#include "nav_map.h"

static void test_layout(void) {
    assert(sizeof(NavPacket) == 128);
    assert(offsetof(NavPacket, magic) == 0x00);
    assert(offsetof(NavPacket, seq) == 0x04);
    assert(offsetof(NavPacket, arrow) == 0x08);
    assert(offsetof(NavPacket, flags) == 0x09);
    assert(offsetof(NavPacket, dist) == 0x0c);
    assert(offsetof(NavPacket, road) == 0x24);
    assert(offsetof(NavPacket, eta) == 0x64);
    assert(offsetof(NavPacket, crc32) == 0x7c);
}

static void test_utf8_copy(void) {
    char buf[10];
    /* "Nguyễn" is 8 UTF-8 bytes; must fit in 10-byte buffer */
    nav_copy_utf8(buf, sizeof buf, "Nguyễn Trãi", 0);
    assert(strcmp(buf, "Nguyễn ") == 0); /* "Nguyễn " = 9 bytes + NUL = 10, 'T' wouldn't fit or 'T' fits: N(1)g(1)u(1)y(1)ễ(3)n(1) (1)=9, T=10 -> cuts before T */

    /* Cutting right inside a 3-byte Vietnamese char must stop cleanly before it */
    char small[7];
    nav_copy_utf8(small, sizeof small, "Nguyễn", 0);
    assert(strcmp(small, "Nguy") == 0);
}

static void test_bridge_parse(void) {
    NavView v;
    assert(nav_parse_bridge("F3N:2:5:42|80 m", "Nguyễn Trãi|Đến nơi 1:28", &v) == 1);
    assert(v.arrow == ARR_LEFT);
    assert(v.flags == 5);
    assert(v.seq == 42);
    assert(v.src == 1);
    assert(strcmp(v.dist, "80 m") == 0);
    assert(strcmp(v.road, "Nguyễn Trãi") == 0);
    assert(strcmp(v.eta, "Đến nơi 1:28") == 0);

    assert(nav_parse_bridge("F3N:11:1:99|10 m", "Đã đến nơi", &v) == 1);
    assert(v.arrow == ARR_ARRIVE);
    assert(strcmp(v.eta, "") == 0);

    assert(nav_parse_bridge("BAD:2:5:42|80 m", "x", &v) == 0);
    assert(nav_parse_bridge("F3N:2:5|80 m", "x", &v) == 0);
    assert(nav_parse_bridge("F3N:abc:1:2|80 m", "x", &v) == 0);
}

static void test_packet_crc_and_file(const char *bin_path) {
    NavPacket pkt;
    fill8(&pkt, 0, sizeof pkt);
    pkt.magic = NAV_MAGIC;
    pkt.seq = 123;
    pkt.arrow = ARR_ROUNDABOUT;
    pkt.flags = NAV_FLAG_ACTIVE | NAV_FLAG_URGENT;
    snprintf(pkt.dist, sizeof pkt.dist, "%s", "90 m");
    snprintf(pkt.road, sizeof pkt.road, "%s", "Vòng xuyến Ngã Sáu");
    snprintf(pkt.eta, sizeof pkt.eta, "%s", "Đến nơi 1:28");
    pkt.crc32 = crc32_update(0, (const u8 *)&pkt, sizeof(NavPacket) - 4);

    NavView v;
    assert(nav_parse_packet(&pkt, &v) == 1);
    assert(v.src == 3 && v.seq == 123 && v.arrow == ARR_ROUNDABOUT);
    assert(strcmp(v.dist, "90 m") == 0);
    assert(strcmp(v.road, "Vòng xuyến Ngã Sáu") == 0);
    assert(strcmp(v.eta, "Đến nơi 1:28") == 0);

    pkt.road[0] ^= 1;
    assert(nav_parse_packet(&pkt, &v) == 0);

    if (bin_path) {
        FILE *f = fopen(bin_path, "rb");
        assert(f != NULL);
        assert(fread(&pkt, 1, sizeof pkt, f) == sizeof pkt);
        fclose(f);
        assert(nav_parse_packet(&pkt, &v) == 1);
        assert(v.seq == 77 && v.arrow == ARR_LEFT);
        assert(strcmp(v.dist, "150 m") == 0);
        assert(strcmp(v.road, "Nguyen Trai") == 0);
        assert(strcmp(v.eta, "10 min - 2.8 km") == 0);
    }
}

static void test_arrows(void) {
    for (int a = 0; a < NAV_ARROW_COUNT; a++) {
        u8 base = NAV_ARROW_MAP[a][0];
        assert(base < NAV_ARROW_BASE_COUNT);
        u32 set_bits = 0;
        for (int i = 0; i < NAV_ARROW_BYTES; i++) {
            u8 b = NAV_ARROWS[base][i];
            while (b) { set_bits += (b & 1u); b >>= 1; }
        }
        assert(set_bits > 400 && set_bits < 6000);
    }
}

static u32 map_pixel(const u8 *buf, u32 x, u32 y) {
    return (buf[64 + y * (MAP_W / 2) + x / 2] >> ((x & 1) ? 0 : 4)) & 15u;
}

/* sample_map.dat was written by the Kotlin encoder (RoadMapTest.writeSimulatorFiles) from real streets. */
static void test_map(const char *sample) {
    static struct { NavPacket pkt; MapBlock map; } file;
    static u8 buf[MAP_BUF_BYTES + 16];
    assert(offsetof(NavPacket, map_len) == 0x0a);
    assert(sizeof file == 1920);

    FILE *f = fopen(sample, "rb");
    assert(f != NULL);
    u32 size = (u32)fread(&file, 1, sizeof file, f) - 128u;
    fclose(f);
    NavView v;
    assert(nav_parse_packet(&file.pkt, &v) == 1 && file.pkt.map_len == size);
    assert(map_valid(&file.map, size) == 1);
    assert(map_valid(&file.map, size - 1) == 0); /* file still being written */
    file.map.body[5] ^= 1;
    assert(map_valid(&file.map, size) == 0);

    /* every direction, corners included: nothing outside the buffer, line where it belongs */
    static const u8 ends[][2] = { {0,0}, {255,0}, {255,239}, {0,239}, {128,0}, {0,120}, {255,255} };
    for (u32 i = 0; i < 7; i++) {
        MapBlock *m = &file.map;
        const u8 body[6] = { 3, 2, 100, 100, ends[i][0], ends[i][1] };
        memcpy(m->body, body, 6);
        m->len = 6;
        m->crc32 = crc32_update(0, body, 6);
        assert(map_valid(m, 18) == 1);
        memset(buf, 0xa5, sizeof buf);
        map_draw(m, buf, 1); /* 2x: ends far outside the picture */
        for (u32 k = MAP_BUF_BYTES; k < sizeof buf; k++) assert(buf[k] == 0xa5);
        assert(map_pixel(buf, 72, 32) == 9); /* (100, 100) seen from the rider at 2x */
        map_draw(m, buf, 0);
        for (u32 k = MAP_BUF_BYTES; k < sizeof buf; k++) assert(buf[k] == 0xa5);
        assert(map_pixel(buf, 100, 100) == 9);
        assert(map_pixel(buf, (100u + ends[i][0]) / 2, (100u + ends[i][1]) / 2) >= 7);
        assert(map_pixel(buf, 40, 200) == 0 || i == 3);
        assert(map_pixel(buf, MAP_POS_X, MAP_POS_Y) == 15);
    }
    file.map.body[1] = 3; /* one point more than there are bytes */
    file.map.crc32 = crc32_update(0, file.map.body, 6);
    assert(map_valid(&file.map, 18) == 0);
}

int main(int argc, char **argv) {
    test_layout();
    test_utf8_copy();
    test_bridge_parse();
    test_packet_crc_and_file(argc > 1 ? argv[1] : NULL);
    test_arrows();
    if (argc > 2) test_map(argv[2]);
    printf("ALL FIT3NAV HOST TESTS PASSED\n");
    return 0;
}
