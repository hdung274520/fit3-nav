# Fit3Nav Protocol Specification

Shared specification between the Android bridge (`com.fit3nav.bridge`) on Galaxy A36 5G and the native `.f3x` C/LVGL app (`watch/fit3nav.c`) on Galaxy Fit3 (`SM-R390`, firmware `R390XXU0AZA3`).

## 1. Maneuver Arrow IDs (`u8 arrow`)

| ID | Name | Meaning |
|---:|---|---|
| 0 | `NONE` | Idle / no route |
| 1 | `STRAIGHT` | Go straight / Continue |
| 2 | `LEFT` | Turn left |
| 3 | `RIGHT` | Turn right |
| 4 | `SLIGHT_LEFT` | Keep / Bear slight left |
| 5 | `SLIGHT_RIGHT` | Keep / Bear slight right |
| 6 | `SHARP_LEFT` | Sharp left |
| 7 | `SHARP_RIGHT` | Sharp right |
| 8 | `UTURN_LEFT` | U-turn left |
| 9 | `UTURN_RIGHT` | U-turn right |
| 10 | `ROUNDABOUT` | Roundabout / Rotary |
| 11 | `ARRIVE` | Destination reached / Arrive |

All text fields are **printable ASCII** (Vietnamese diacritics are transliterated by the Android bridge) because the built-in Roboto fonts on Fit3 are ASCII-only.

---

## 2. Transport A (Default): Notification Bridge via RAM Notice Table

Uses the normal paired Samsung Galaxy Wearable Bluetooth link — **zero NAND writes**, **no RFCOMM conflict**, works alongside Galaxy Wearable.

- **Android package**: `com.fit3nav.bridge`
- **Watch firmware API**: `0x2c0ed1f8(buf, 1, group, idx, &count)` (scans groups `0..63` in RAM)
  - Record offsets (verified on R390XXU0AZA3): `+0x124` `seq_id` (`u32`), `+0x1b8` `title`, `+0x25a` `text`, `+0x524` Android package name.
- **Title format** (`+0x1b8`):
  ```text
  F3N:<arrow>:<flags>:<seq>|<distance>
  ```
  - `<arrow>`: decimal `0..11`
  - `<flags>`: decimal bitmask (`1` = active, `2` = vibrate, `4` = urgent `< 100 m`)
  - `<seq>`: monotonically increasing decimal sequence number
  - `<distance>`: ASCII string, e.g. `150 m`, `1.2 km` (or `DONE` when stopped)
  - Example: `F3N:2:5:42|80 m`
- **Text format** (`+0x25a`):
  ```text
  <road>|<eta>
  ```
  - Example: `Nguyen Trai|12 min - 3.4 km`

---

## 3. Transport B (Optional): RFCOMM Channel 29 (`/user/nav.dat`)

Uses Fit3's built-in RFCOMM file service (requires `spp` firmware patch; close Galaxy Wearable during active session).

- **UUID**: `db764ac8-4b08-7f25-aafe-59d03c27bae3` (fallback RFCOMM channel `29`)
- **Target path**: `/user/nav.dat`
- **Framing** (verified against `fit3-toolkit`):
  1. `-> "300"` / `<- "300"`
  2. `-> "33bin,/user/nav.dat,<size>"` / `<- "330"`
  3. `-> <payload: 128-byte packet + optional map block> + <4-byte IEEE CRC32 LE>` / `<- "310"`
  4. `-> "32"` / `<- "320"`
  5. Sleep 250 ms → `-> "34"` / `<- "340"`
  6. Close socket cleanly.
- **Throttling**: Minimum 1.5 s between writes (3 s for map-only updates), only when content changes.

### Binary Packet (`NavPacket`, 128 bytes, little-endian)

| Offset | Size | Type | Field |
|---:|---:|---|---|
| `0x00` | 4 | `u32` | `magic` = `0x3156414E` (`"NAV1"`) |
| `0x04` | 4 | `u32` | `seq` (monotonic sequence counter) |
| `0x08` | 1 | `u8` | `arrow` (`0..11`) |
| `0x09` | 1 | `u8` | `flags` (`bit0`=active, `bit1`=vibrate, `bit2`=urgent) |
| `0x0A` | 2 | `u16` | `map_len`: bytes of the map block after this packet, `0` = no map |
| `0x0C` | 24 | `char[24]` | `dist` (NUL-terminated ASCII) |
| `0x24` | 64 | `char[64]` | `road` (NUL-terminated ASCII) |
| `0x64` | 24 | `char[24]` | `eta` (NUL-terminated ASCII) |
| `0x7C` | 4 | `u32` | `crc32` (IEEE CRC-32 of bytes `0x00..0x7B`) |

When `active` is 0 and a map follows, `dist` holds the speed (`32 km/h`) and `road` the current street.

### Map block (`MapBlock`, `map_len` = 12 + `len` bytes, at most 1792)

Appended to the packet in the same file, so one update is one write of at most 1920 bytes (one 2 KB NAND page). Older watch apps read only the first 128 bytes and ignore it.

| Offset | Size | Type | Field |
|---:|---:|---|---|
| `0x00` | 4 | `u32` | `magic` = `0x3150414D` (`"MAP1"`) |
| `0x04` | 2 | `u16` | `len`: bytes of `body` (at most 1780) |
| `0x06` | 2 | `u16` | `near`: 1 = show the middle at 2x until the user swipes to zoom |
| `0x08` | 4 | `u32` | IEEE CRC-32 of `body` |
| `0x0C` | `len` | | `body`: polylines `u8 class, u8 n, n * (u8 x, u8 y)` |

- `class`: 1 side street, 2 secondary/tertiary, 3 primary or larger, 4 the route ahead.
- `x` 0..255, `y` 0..239 are map pixels, already rotated so that the travel direction is up; the rider is at (128, 168). One pixel is 3 m.
