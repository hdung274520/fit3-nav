# Fit3Nav — App Chỉ Đường Chuyên Dụng Cho Galaxy Fit3 + Galaxy A36 5G

Giao diện **Automotive OLED Cockpit** (v2.0.0) hiển thị **mũi tên rẽ lớn (96×96)** với khung viền đổi màu theo độ khẩn cấp, **khoảng cách đậm (48 px)**, **tên đường**, **ETA** và rung cảnh báo trên màn hình 1.6" của **Samsung Galaxy Fit3 (SM-R390)** do app trên **Galaxy A36 5G** tự tính đường hoặc theo Google Maps, kèm **Live Watch Mirror** ngay trên điện thoại.

## Kiến trúc Dual Transport

| Chế độ | Cơ chế thật trên Fit3 | Ưu điểm | Lưu ý |
|---|---|---|---|
| **RFCOMM Ch.29 (`SPP` - Mặc định)** | App Android kết nối UUID `db764ac8-4b08-7f25-aafe-59d03c27bae3` (ch.29) ghi gói nhị phân 128 byte `/user/nav.dat` có CRC-32 | Chạy trực tiếp, không bị One UI/Wearable lọc, **chạy song song cùng Galaxy Wearable** (nhờ bản vá `spp` cho phép client thứ 2) | Tự động nhận diện MAC Fit3; cập nhật mỗi ≥ 1.5s khi nội dung đổi |
| **Notification Bridge (Tùy chọn)** | App Android đẩy thông báo định dạng `F3N:...` → app `.f3x` quét RAM Fit3 (`0x2c0ed1f8`) | Không ghi NAND | Trên One UI 7 có thể bị Samsung Wearable lọc |

Chi tiết gói tin xem tại [protocol.md](protocol.md).

---

## Cấu trúc thư mục

- `watch/fit3nav.c`: App native freestanding C/LVGL (`.f3x`) cho Galaxy Fit3 (`R390XXU0AZA3`).
- `watch/nav_proto.h`: Parser giao thức chung (không libc, không `.data`/`.bss`).
- `watch/nav_arrows.h` & `watch/fit3nav_icon.png`: 12 mũi tên 96×96 + icon app 64×64 (sinh bởi `tools/gen_arrows.py`).
- `android/`: Project Kotlin/Gradle (`com.fit3nav.bridge`) mở trực tiếp bằng Android Studio.
- `tools/build_watch.sh` & `tools/install_watch.sh`: Script biên dịch và cài `fit3nav.f3x` qua `yksen/fit3-toolkit`.
- `tools/send_test_nav.py`: Tool PC gửi thử gói `/user/nav.dat` qua RFCOMM ch.29.

---

## Hướng dẫn triển khai từng bước

### Bước 1: Kiểm tra firmware Galaxy Fit3 (Bắt buộc)
Trên Fit3: **Settings → About band → Software information** (hoặc trong **Galaxy Wearable → Band settings → About band → Software information**).
- Phải đúng mã build **`R390XXU0AZA3`** (hiện `fit3-toolkit` chỉ hỗ trợ đúng bản này; khác mã sẽ bị từ chối build để tránh brick).
- Cài sẵn **Application Hub** từ `yksen/fit3-toolkit` (dùng app Android chính thức của `fit3-toolkit` hoặc lệnh `build_firmware.py` + `f3_flash.py`), rồi mở Application Hub trên đồng hồ **ít nhất 1 lần** để tạo thư mục `/user/hub`.

### Bước 2: Tải `fit3nav.f3x` và `Fit3NavBridge-*-release.apk`

**Cách nhanh nhất (không cần cài Android Studio hay ARM toolchain):**
1. Vào mục **[Releases](https://github.com/hdung274520/fit3-nav/releases/latest)** trên GitHub tải trực tiếp `fit3nav.f3x` và `Fit3NavBridge-v1.0.0-release.apk` về **Galaxy A36 5G** (không cần giải nén zip).
2. Cài `Fit3NavBridge-v1.0.0-release.apk` lên điện thoại *(nếu Play Protect nhắc chứng chỉ tự ký, chọn **Xem thêm chi tiết → Vẫn cài đặt**)*.
3. Cài `fit3nav.f3x` lên đồng hồ bằng tab **Apps** của app Android `fit3-toolkit`.

**Hoặc tự build thủ công trên PC Linux:**
```bash
sudo apt install gcc-arm-none-eabi binutils-arm-none-eabi python3-numpy python3-pil
chmod +x tools/build_watch.sh tools/install_watch.sh
./tools/build_watch.sh
# Kết quả: build/fit3nav.f3x

# Cài từ PC Linux qua Bluetooth (nhớ tắt Galaxy Wearable trước):
export F3_ADDR=AA:BB:CC:DD:EE:FF   # thay bằng MAC Bluetooth của Fit3
./tools/install_watch.sh
```

### Bước 3: Thiết lập trên Galaxy A36 5G
*(Nếu tự build Android thay vì tải APK từ Actions: mở thư mục `android/` bằng **Android Studio** → Run lên máy.)*
Trong app **Fit3Nav Bridge**:
   - Bấm **Cấp quyền Vị trí, Bluetooth, Thông báo** (chọn vị trí **Chính xác**).
   - **Nếu dùng Notification Bridge**: mở **Galaxy Wearable → Band settings → Notifications → App notifications** → bật cho **Fit3Nav Bridge**.
   - **Nếu dùng RFCOMM Ch.29**: chọn chế độ RFCOMM, bấm **Pick** để chọn MAC của Galaxy Fit3, và đóng Galaxy Wearable trước khi chạy.
3. Mở **Fit3Nav** trong Application Hub trên Fit3, rồi bấm **Send Test Turn** trên điện thoại để kiểm tra ngay tại bàn!

### Trả lại app Đồng hồ Thế Giới (World Clock) & Mở nhanh bằng nút cạnh
Mặc định `fit3-toolkit` đè Application Hub lên **World Clock (`0x2b`)**. Để giữ nguyên Đồng hồ Thế Giới, bạn có thể build lại firmware đặt Hub lên một app ít dùng khác (vd **Calculator** hoặc **Camera Remote**) bằng file `stock-aza3.bin` của bạn:
```bash
chmod +x tools/build_firmware_slot.sh
./tools/build_firmware_slot.sh /path/to/stock-aza3.bin Calculator "Fit3 Hub"
# Rồi flash file build/hub-calculator.bin (qua PC hoặc tab Debug của fit3-toolkit trên điện thoại)
```
Sau đó trên Fit3 vào **Settings → Buttons / Advanced → Double press** chọn app vừa thay (`Calculator` / `Fit3 Hub`) để **bấm đúp nút cạnh hông mở nhanh trong 0.5 giây** mà không cần vào danh sách app.

### Dẫn đường và bản đồ (v2.2.0)
1. Cài **cả hai** bản mới: `fit3nav.f3x` lên đồng hồ và APK lên điện thoại; chọn kênh **RFCOMM** (hoặc Cả hai) để có bản đồ.
2. Trong app điện thoại nhập nơi muốn đến rồi bấm **Tìm**, hoặc trong Google Maps bấm **Chia sẻ → Dẫn đường trên Fit3**. Chọn đúng địa điểm trong danh sách.
3. Đi. App tự tính lại đường khi bạn đi lệch quá 40 m. Bấm **Dừng dẫn đường** để kết thúc, **Tắt bản đồ** để tắt hẳn GPS.

**Hoặc dẫn bằng Google Maps:** bấm **Tìm và dẫn bằng Google Maps**, tìm và bấm bắt đầu chỉ đường trong Google Maps như bình thường. Đồng hồ nhảy theo thông báo chỉ đường của Google (có tránh kẹt xe). Lần đầu cần bật quyền truy cập thông báo cho Fit3Nav; nếu máy báo "Cài đặt bị hạn chế", vào App Info → ⋮ → Cho phép cài đặt bị hạn chế. Google không chia sẻ lộ trình, nên bản đồ chỉ tô con đường sắp rẽ vào.

- Lộ trình được tô **xanh dương** trên bản đồ, bản đồ xoay theo hướng đi. Khi không dẫn đường, đồng hồ hiện bản đồ, tốc độ và tên đường.
- Tuyến đường dành cho **xe máy**, tối đa 200 km, không biết tình trạng kẹt xe. Tìm địa điểm chỉ trong Việt Nam.
- Miễn phí, không cần API key: [Valhalla của FOSSGIS](https://valhalla.openstreetmap.de) (tính đường), [Nominatim](https://nominatim.org) (tìm địa điểm), [OpenFreeMap](https://openfreemap.org) (bản đồ), dữ liệu © OpenStreetMap. Đây là máy chủ cộng đồng: chúng biết điểm đi, điểm đến của bạn và có thể tạm ngưng.
- Cần mạng khi tìm địa điểm và tính đường. Đã có tuyến thì mất mạng vẫn dẫn tiếp được.

### Mô phỏng màn hình Fit3 trên PC
Chạy đúng file `.f3x` đã build (mã ARM thật) và xuất ảnh 256×402:
```bash
sudo apt install fonts-roboto-unhinted && pip install unicorn pillow
python3 tools/sim_watch.py build/sim watch/sample_map.dat
```

### Thao tác trên đồng hồ Fit3
- **Vuốt lên / xuống trên bản đồ**: thu nhỏ (khoảng 770 × 720 m) / phóng to (khoảng 380 × 360 m). Khi chưa vuốt, bản đồ tự thu nhỏ lúc chạy trên 45 km/h.
- **Chạm bản đồ**: chuyển sang màn hình mũi tên lớn. **Chạm ô mũi tên**: quay lại bản đồ.
- **Chạm pill `AWAKE`** (hoặc ô mũi tên khi không có bản đồ): Bật/tắt chế độ giữ sáng màn hình (`AWAKE` / `AUTO`).
- **Vuốt từ trái sang phải**: Thoát app (tự động khôi phục chế độ tắt màn hình bình thường).
- **Màu sắc trực quan**: Xanh lá `#00E676` (bình thường), Vàng cam `#FFC107` (còn `≤ 100 m`), Xanh dương `#29B6F6` (vòng xuyến / đã đến nơi).
