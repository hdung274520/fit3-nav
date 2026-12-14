#!/usr/bin/env python3
"""Encode and optionally send a 128-byte /user/nav.dat test packet to Galaxy Fit3 over RFCOMM ch.29."""
import argparse, socket, struct, sys, time, zlib

MAGIC = 0x3156414E  # "NAV1"
PACKET_FMT = "<IIBB2s24s64s24s"
CHANNEL = 29
TARGET = "/user/nav.dat"

ARROWS = {
    "none": 0, "straight": 1, "left": 2, "right": 3,
    "slight_left": 4, "slight_right": 5, "sharp_left": 6, "sharp_right": 7,
    "uturn_left": 8, "uturn_right": 9, "roundabout": 10, "arrive": 11,
}


def clean_ascii(s, cap):
    out = "".join(c if 32 <= ord(c) < 127 else " " for c in s).strip()
    return out[:cap - 1].encode("ascii").ljust(cap, b"\0")


def encode_packet(seq, arrow, dist, road, eta="", active=True, vib=True, urgent=False):
    flags = (1 if active else 0) | (2 if vib else 0) | (4 if urgent else 0)
    body = struct.pack(
        PACKET_FMT, MAGIC, seq, arrow, flags, b"\0\0",
        clean_ascii(dist, 24), clean_ascii(road, 64), clean_ascii(eta, 24),
    )
    crc = zlib.crc32(body) & 0xFFFFFFFF
    pkt = body + struct.pack("<I", crc)
    assert len(pkt) == 128
    return pkt


def push_rfcomm(addr, payload):
    s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
    s.settimeout(15)
    s.connect((addr, CHANNEL))
    try:
        def expect(want):
            buf = b""
            while len(buf) < len(want):
                chunk = s.recv(len(want) - len(buf))
                if not chunk:
                    raise RuntimeError(f"EOF waiting for {want!r}")
                buf += chunk
            if buf != want:
                raise RuntimeError(f"Expected {want!r}, got {buf!r}")

        time.sleep(0.2)
        s.sendall(b"300"); expect(b"300")
        s.sendall(f"33bin,{TARGET},{len(payload)}".encode("ascii")); expect(b"330")
        crc = zlib.crc32(payload) & 0xFFFFFFFF
        s.sendall(payload + struct.pack("<I", crc)); expect(b"310")
        s.sendall(b"32"); expect(b"320")
        time.sleep(0.25)
        s.sendall(b"34"); expect(b"340")
    finally:
        s.close()


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--addr", help="Fit3 Bluetooth MAC (omit with --dump to test encoding only)")
    ap.add_argument("--seq", type=int, default=1)
    ap.add_argument("--arrow", choices=sorted(ARROWS), default="left")
    ap.add_argument("--dist", default="150 m")
    ap.add_argument("--road", default="Nguyen Trai")
    ap.add_argument("--eta", default="10 min - 2.8 km")
    ap.add_argument("--urgent", action="store_true")
    ap.add_argument("--dump", help="Write raw 128-byte packet to a file instead of BT")
    a = ap.parse_args()

    pkt = encode_packet(a.seq, ARROWS[a.arrow], a.dist, a.road, a.eta, urgent=a.urgent)
    if a.dump:
        with open(a.dump, "wb") as f:
            f.write(pkt)
        print(f"wrote {len(pkt)} bytes to {a.dump} (crc={struct.unpack_from('<I', pkt, 124)[0]:#010x})")
        return 0
    if not a.addr:
        ap.error("--addr or --dump is required")
    push_rfcomm(a.addr, pkt)
    print(f"sent seq={a.seq} arrow={a.arrow} dist={a.dist!r} road={a.road!r} to {a.addr}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
