# Sổ Tay Test Tay Trên Điện Thoại & Đọc Mini-Log 3 Dòng (`GenshinBot`)

Tài liệu này hướng dẫn quy trình kiểm thử trực tiếp trên điện thoại Android trước khi treo máy dài (6–8 tiếng) và cách đọc nhanh hộp **Mini-Log 3 dòng** trong menu nổi để bắt lỗi ngay trong game.

---

## 1. Checklist Chuẩn Bị Trước Khi Vào Game

1. **Cấp đủ 3 quyền trong tab `Cài đặt` của app GenshinBot:**
   - **Overlay (`Hiển thị trên ứng dụng khác`)**: Bắt buộc để hiện bong bóng & menu nổi.
   - **Trợ năng (`Accessibility -> GenshinBot`)**: Bắt buộc để tự động bấm/giữ/kéo cần di chuyển và nhận phím cứng `Vol-` dừng khẩn cấp.
   - **Soi màu nút Q (`MediaProjection`)**: Khuyến nghị bật cho chế độ Bí cảnh. Trên **Android 14+**, hộp thoại hệ thống sẽ hỏi chia sẻ 1 ứng dụng hay toàn màn hình → **chọn "Toàn bộ màn hình"** để không bị mất khung hình khi xoay màn hình hoặc đổi cửa sổ.
2. **Chống hệ thống giết ngầm khi treo 6–8 tiếng:**
   - Vào *Cài đặt ứng dụng → GenshinBot → Pin*: chọn **Không hạn chế (Unrestricted)**.
   - Khóa ứng dụng GenshinBot trên màn hình đa nhiệm (Recent Apps) nếu dùng Xiaomi (HyperOS/MIUI), Oppo/Realme (ColorOS), Vivo (OriginOS) hoặc Samsung (tắt *Put unused apps to sleep*).
3. **Đặt đúng thứ tự đội hình trong game (chế độ Xả nhựa / Bí cảnh):**
   - **Team Mavuika:** `#1 Mavuika` → `#2 Xilonen` → `#3 Citlali` → `#4 Bennett`.
   - **Team Flins:** `#1 Flins` → `#2 Ineffa` → `#3 Sucrose` → `#4 Aino`.
   - Luôn đứng ở nhân vật `#1` trước khi bấm **Bắt đầu**.

---

## 2. Quy Trình Test Tay Trên Điện Thoại (7 Bài Test Thực Chiến)

### Bài 1: Căn chỉnh & kiểm tra kẹp biên 9 nút (16:9, 19.5:9, 20:9, 21:9)
1. Mở Genshin Impact, xoay ngang máy hoàn toàn, vào khu vực có đủ nút chiến đấu.
2. Mở bong bóng nổi → bấm **`Xem nút`** ở hàng công cụ dưới cùng.
3. Kiểm tra vị trí 9 chấm tròn (`Cần đi`, `Đánh`, `E`, `Q`, `T.Tác`, `Đ.Cụ`, `S1`, `S2`, `S3`) và nhãn **`Đích kéo`** phía trên nút `Cần đi`.
4. Nếu lệch, bấm **`Chỉnh nút`**, chọn nhanh mẫu **`Tỷ lệ nhanh: 16:9 / 19.5:9 / 20:9`** ở thanh trên cùng để khớp gần đúng ngay, sau đó tinh chỉnh kéo từng chấm vào **đúng tâm** nút (hệ thống tự né vùng tai thỏ/thanh vuốt điều hướng) rồi bấm **`Lưu`**.
5. **Tiêu chí ĐẠT:**
   - Không có nút nào bị kẹt dưới tai thỏ hoặc trôi ra mép màn hình.
   - Mini-log hiện `Đã lưu tọa độ 9 nút`.
   - Bấm **`Kiểm tra`** trên menu nổi báo `Đủ 9/9 nút trong vùng an toàn`.

### Bài 2: Test nhận diện màu nút Q ở nhiều mức sáng
1. Đảm bảo góc trên bên phải panel hiện `Trợ năng OK • Soi Q Bật`. Nếu `Soi Q Tắt`, bấm **`Soi Q`** để cấp quyền.
2. **Trường hợp 1 (Q chưa đầy — nền tối & nền sáng):** Xả hết nộ nhân vật, xoay camera nhìn nền đá tối và nhìn lên trời sáng, mỗi lần bấm **`Test Q`**.
   - **Tiêu chí ĐẠT:** Mini-log báo `Test Q: CHƯA (...)`, không báo nhầm `ĐẦY`.
3. **Trường hợp 2 (Q đã đầy — sáng thường & giảm độ sáng màn hình xuống ~40%):** Nạp đầy nộ nhân vật (thử với nhân vật Hỏa/Lôi/Băng), bấm **`Test Q`**.
   - **Tiêu chí ĐẠT:** Mini-log báo `Test Q: ĐẦY (Màu nguyên tố / Viền phát sáng / Lõi sáng mạnh) S=... V=...`.

### Bài 3: Test chạy từ cửa bí cảnh & xoay combo Mavuika / Flins
1. Vào bí cảnh, đứng ngay tại cửa sau khi load xong (nhân vật `#1` đứng sân).
2. Mở panel → tab **`Xả nhựa`** → bật **`Bật chế độ Bí cảnh`** → chọn **Team Mavuika** (hoặc **Team Flins**).
3. Bật công tắc **`Chạy từ cửa tới chìa`** → bấm **`Bắt đầu`**.
4. Quan sát:
   - Bot chạm đóng popup hướng dẫn (nếu có), kéo `Cần đi` thẳng lên `1850ms`, bấm `T.Tác` 2 lần để mở chìa.
   - Đánh hết 1 lượt combo: nhân vật đổi đúng thứ tự (`#1 -> #2 -> #4 -> #3 -> #1`) và quay lại `#1` cuối lượt.
   - Khi xong quái, bot **không** tự nhận thưởng bằng nhựa.

### Bài 4: Test ngắt combo giữa chừng (`Tạm dừng` / `Tiếp tục` / `Dừng ngay` / `Vol-`)
1. Khi combo Mavuika hoặc Flins đang chạy đến khoảng giữa (VD: đang ở Bennett hoặc Aino):
   - Chạm bong bóng mở panel → bấm **`Tạm dừng`**.
   - **Kiểm tra:** Bot ngừng bấm ngay lập tức; bong bóng chuyển viền vàng + hiện ký hiệu `||`; đồng hồ thời gian chạy đứng yên.
2. Chờ 15 giây, bấm **`Tiếp tục`**.
   - **Kiểm tra:** Mini-log hiện `Tiếp tục <Team> (bước X/Y)` đúng bước đang dở, **không** tăng nhầm số lượt và **không** nhảy về bước 1 làm lệch nhân vật.
3. Khi bot đang chạy tiếp, bấm phím cứng **Giảm âm lượng (`Vol-`)** ở cạnh máy.
   - **Kiểm tra:** Bot dừng hẳn về trạng thái `Đang dừng`, mini-log hiện `Dừng khẩn cấp (Vol-)`.

### Bài 5: Test mất quyền Trợ năng giữa chừng
1. Cho bot chạy ở chế độ `Skip hội thoại` hoặc `Bí cảnh`.
2. Vuốt ra màn hình chính → vào *Cài đặt điện thoại → Trợ năng* → **tắt** dịch vụ `GenshinBot`.
3. Quay lại mở panel nổi:
   - **Tiêu chí ĐẠT:** Bot **tự động chuyển sang Tạm dừng** ngay tại bước bị ngắt (không bấm loạn ra màn hình Cài đặt), badge trên góc chuyển đỏ `Trợ năng Tắt`, mini-log hiện `Mất Trợ năng — tạm dừng (...)`.
4. Bật lại Trợ năng cho `GenshinBot`, quay lại game:
   - **Tiêu chí ĐẠT:** Badge đổi xanh `Trợ năng OK`, mini-log hiện `Trợ năng đã bật lại — bấm Tiếp tục`. Bấm **`Tiếp tục`** để chạy tiếp bình thường.

### Bài 6: Test tụt khung hình (FPS drop / lag spike)
1. Trong game, hạ cài đặt đồ họa hoặc vừa chạy bot vừa bật quay màn hình/nhiều hiệu ứng nổ để mô phỏng tụt FPS.
2. Quan sát mini-log khi có khung hình khựng nhẹ:
   - Nếu cảm ứng bị trễ, mini-log tự ghi `Lag +...ms — giãn nhịp +...ms` để chờ animation kịp chạy xong.
   - Nếu cử chỉ bị hệ thống hủy giữa chừng, mini-log ghi `Thử lại <tên bước> (CANCELLED)` và bấm lại đúng bước đó 1 lần để giữ đúng nhịp đổi nhân vật.

### Bài 7: Test tự dừng & độ ổn định treo máy dài (1–8 tiếng)
1. Trong phần **`Tự dừng treo máy`**, chọn thử `5 lượt` hoặc `15p` và cho chạy thực tế để xác nhận bot tự dừng chuẩn xác (`Tự dừng: đạt ...`).
2. Trước khi treo máy 6–8 tiếng qua đêm:
   - Chọn mốc `Tự dừng` mong muốn (hoặc `Tắt` nếu muốn chạy liên tục).
   - Thu gọn panel về dạng bong bóng: khi thu gọn, bot tự chuyển nhịp kiểm tra UI sang **2 giây/lần** (giảm 75% wake-up CPU), **ngủ hẳn (0ms)** khi đang tạm dừng, dùng cache tọa độ 9 nút trên RAM và giữ khung soi Q tối đa `960px` (chỉ ~3.1–4.1 MB RAM cho 2 buffer RGBA).
   - Nếu cần tắt nhanh Soi Q mà không mở menu, kéo thanh thông báo Android và bấm trực tiếp nút **`Tắt soi Q`**.
   - Sau 30–60 phút hoặc khi kết thúc phiên, bấm nút **`Log 50`** (hoặc chạm vào khung Mini-Log) để copy toàn bộ báo cáo 50 dòng và kiểm tra chỉ số `Lag / Retry / Mất Trợ năng`.

---

## 3. Cách Đọc Nhanh Trạng Thái Bong Bóng & Mini-Log 3 Dòng

### A. Tín hiệu nhanh trên Bong Bóng & Thanh Tiêu Đề
| Vị trí | Hiển thị | Ý nghĩa |
|---|---|---|
| **Viền + chấm bong bóng** | **Xanh lá** | Bot đang chạy bình thường (`RUNNING`) |
| **Viền + chấm bong bóng** | **Vàng** kèm chữ **`\|\|`** | Bot đang tạm dừng (`PAUSED`) — có thể do người dùng bấm hoặc tự tạm dừng khi mất Trợ năng / lỗi cảm ứng liên tiếp |
| **Viền + chấm bong bóng** | **Cam vàng** (không có chữ) | Bot đang nghỉ (`IDLE`) |
| **Chữ trên bong bóng** | **`12s`**, **`5s`**... | Đếm ngược tới lượt chạy tiếp theo (khi delay ≥ 1.5s, VD: Vương Thụ Chi Duệ) |
| **Góc trên phải panel** | **`Trợ năng OK • Soi Q Bật`** | Đủ toàn bộ quyền để chạy tối ưu |
| **Góc trên phải panel** | **`Trợ năng Tắt`** (chữ đỏ) | Dịch vụ Trợ năng chưa bật hoặc vừa bị hệ thống tắt |

### B. Bảng Tra Cứu Mini-Log 3 Dòng (Bắt Lỗi Nhanh Trong Game)
Hộp Mini-Log luôn giữ đúng **3 dòng sự kiện mới nhất** (từ trên xuống dưới, **dòng dưới cùng là mới nhất**):

| Dòng hiển thị trên Mini-Log | Ý nghĩa | Mức độ | Hành động nhanh trong game |
|---|---|---|---|
| `Bắt đầu: <Chế độ / Bí cảnh>` | Phiên chạy mới vừa khởi động sạch từ bước 1 | Bình thường | Không cần làm gì |
| `Combo <Team> • Lượt #N` | Bắt đầu vòng xoay combo thứ `N` | Bình thường | Theo dõi số lượt đã chạy |
| `Tiếp tục <Team> (bước X/Y)` | Tiếp tục đúng bước đang dở sau khi `Tạm dừng` | Bình thường | Xác nhận đúng nhân vật đang đứng sân |
| `Di chuyển tới chìa (1850ms)` / `Mở chìa bí cảnh` | Bot đang kéo cần đi tới chìa và bấm Tương tác mở khiêu chiến | Bình thường | Nếu chạy lệch chìa → vào `Chỉnh nút` chỉnh lại tâm `Cần đi` và `T.Tác` |
| `<Tên> Q: Đầy (Màu nguyên tố / Viền phát sáng / Lõi sáng mạnh, S=...)` | Soi màu xác nhận nút Q đã đầy → bấm Q và chờ hết hoạt ảnh nộ | Bình thường | Không cần làm gì |
| `<Tên> Q: Chưa đầy (S=... V=...)` | Nút Q chưa nạp đầy → bot bỏ qua Q, bấm đánh thường fallback rồi chuyển nhân vật | Bình thường | Nếu trong game thấy Q đã đầy mà vẫn báo `Chưa đầy` → mở `Chỉnh nút` kéo chấm `Q` vào đúng tâm nút Q |
| `<Tên> Q: Bấm thẳng (Soi Q tắt)` | Chưa bật quyền `Soi Q` (hoặc màn hình vừa xoay chưa có frame mới) → bot bấm thẳng Q theo timer mặc định | Cảnh báo nhẹ | Bấm nút `Soi Q` nếu muốn soi trạng thái nộ chính xác |
| `Test Q: Chưa bật Soi Q` | Bấm `Test Q` khi `ScreenCaptureService` chưa chạy | Cảnh báo nhẹ | Bấm `Soi Q` và chọn chia sẻ **Toàn bộ màn hình** |
| `Lag +Xms — giãn nhịp +Yms` | Game/máy vừa tụt FPS khiến cử chỉ kéo dài hơn dự kiến `X` ms → bot tự nới nhịp thêm `Y` ms | Cảnh báo nhẹ | Nếu xuất hiện liên tục → hạ đồ họa game xuống Thấp/30FPS hoặc tháo ốp cho mát máy |
| `Thử lại <Bước> (CANCELLED)` / `(TIMED_OUT)` / `(DISPATCH_FAILED)` | Một thao tác chạm/giữ bị game giật, hộp thoại hệ thống che hoặc chậm phản hồi → bot tự bấm lại bước đó 1 lần | Cảnh báo | Kiểm tra xem có thông báo pin yếu / tin nhắn nổi che màn hình không |
| `Bỏ qua <Bước> (...)` | Bước đó lỗi cả ở lần thử lại → bot bỏ qua để không kẹt vòng lặp | Cảnh báo | Nếu hay xảy ra ở bước đổi nhân vật (`S1`/`S3`) → kiểm tra lại tọa độ 9 nút |
| `Lỗi cảm ứng liên tiếp (4) — tự tạm dừng` | 4 cử chỉ liên tiếp thất bại hoặc quá thời gian chờ → bot tự tạm dừng an toàn | **Lỗi cần xử lý** | Đóng mọi popup hệ thống / kiểm tra Trợ năng có bị treo không → bấm `Tiếp tục` hoặc tắt/bật lại Trợ năng |
| `Mất Trợ năng — tạm dừng (X/Y)` | Quyền Trợ năng bị tắt hoặc hệ thống kill ngầm giữa combo ở bước `X/Y` | **Lỗi cần xử lý** | Vào Cài đặt bật lại Trợ năng `GenshinBot` + tắt tối ưu pin, quay lại game bấm `Tiếp tục` |
| `Trợ năng đã bật lại — bấm Tiếp tục` | Dịch vụ Trợ năng đã kết nối lại thành công sau khi mất kết nối | Sẵn sàng | Quay vào màn hình game rồi bấm `Tiếp tục` |
| `Chưa bật Trợ năng — vào app bật bước 2` | Bấm chạy khi chưa cấp quyền Trợ năng | **Lỗi cần xử lý** | Mở app GenshinBot → tab `Cài đặt` → mục `2. Dịch vụ Trợ năng` |
| `Tạm dừng (#N)` | Đang tạm dừng ở lượt `#N`, thời gian chạy đã đóng băng | Bình thường | Bấm `Tiếp tục` để đánh tiếp hoặc `Dừng ngay` để kết thúc |
| `Tự dừng: đạt X lượt` / `đạt Y phút` | Đã hoàn thành mốc hẹn giờ / số lượt tự dừng | Hoàn tất | Kiểm tra kết quả farm và nghỉ máy |
| `Dừng khẩn cấp (Vol-)` | Người dùng bấm phím cứng Giảm âm lượng để ngắt ngay lập tức | Bình thường | An toàn, toàn bộ thao tác đã hủy sạch |
| `Dọn bộ đệm RAM (trim=...)` / `Cảnh báo thiếu RAM — đã dọn cache` | Android báo thiếu bộ nhớ nền → bot tự giải phóng cache icon catalog để tránh bị LMK giết ngầm | Thông tin | Không cần thao tác; nếu xuất hiện dày đặc nên đóng bớt app nền khác |
| `Màn hình khóa/tắt — đã tự tạm dừng` | Điện thoại bị khóa hoặc tắt màn hình khi bot đang chạy → tự tạm dừng giữ nguyên bước combo | An toàn | Mở khóa vào lại game rồi bấm `Tiếp tục` |
| `Rời cửa sổ game — đã tự tạm dừng` | Người dùng chuyển khỏi Genshin Impact sang Màn hình chính / Cài đặt / ứng dụng khác | An toàn | Tránh bấm nhầm ngoài game; quay lại Genshin bấm `Tiếp tục` |
| `Đã áp dụng cấu hình JSON mới` | Vừa khôi phục thành công tệp JSON sao lưu vào menu nổi | Bình thường | Bấm `Xem nút` để kiểm tra lại vị trí 9 nút |
| `Cảnh báo nhiệt độ cao ...` / `Cảnh báo pin sắp chạm ngưỡng ...` | Máy đang tiệm cận ngưỡng nhiệt (`-2°C`) hoặc ngưỡng pin (`+5%`) | Cảnh báo | Tháo ốp lưng, giảm độ sáng hoặc cắm sạc mát nếu cần |
| `Quá nhiệt X°C ≥ Y°C — tự tạm dừng an toàn` | Nhiệt độ pin vượt ngưỡng an toàn (mặc định `42°C`) → bot tự tạm dừng, nhả sạch cử chỉ | **An toàn** | Để máy hạ nhiệt dưới ngưỡng rồi bấm `Tiếp tục` |
| `Pin yếu X% ≤ Y% — tự tạm dừng an toàn` | Phần trăm pin chạm ngưỡng an toàn (mặc định `15%`) → bot tự tạm dừng | **An toàn** | Cắm sạc và bấm `Tiếp tục` |
| `Tự dừng: hết Nhựa (X/Y lượt, 20/40/lượt)` | Đã đánh đủ đúng số lượt theo tổng Nhựa đã thiết lập | Hoàn tất | Nhận thưởng bí cảnh thủ công và nghỉ máy |
| `Tạm dừng khẩn cấp (Vol-)` | Bấm phím cứng Giảm âm lượng ở chế độ `Tạm dừng` (bấm lần 2 khi đang tạm dừng sẽ dừng hẳn) | Bình thường | Bấm `Tiếp tục` khi sẵn sàng |

---

## 5. Sao Lưu & Khôi Phục Cấu Hình Bằng JSON (Không Cần Căn Lại 9 Nút Khi Cài Lại APK)

### A. Sao lưu (Export JSON)
1. Mở ứng dụng **GenshinBot** → sang tab **`Cài đặt`** → mục **`SAO LƯU & KHÔI PHỤC CẤU HÌNH (JSON)`**.
2. Bấm **`Sao chép cấu hình JSON`** — toàn bộ tọa độ 9 nút, ngưỡng soi màu nút Q, đội hình Mavuika/Flins, mức độ mờ và mốc tự dừng sẽ được sao chép vào bộ nhớ tạm.
3. Dán chuỗi JSON này vào Ghi chú / Tin nhắn tự gửi để lưu lại trước khi gỡ hoặc cài bản APK mới.

### B. Khôi phục (Import JSON)
1. Sao chép chuỗi JSON đã lưu ở trên.
2. Mở **GenshinBot** → tab **`Cài đặt`** → bấm **`Dán & Khôi phục cấu hình JSON`**.
   - Nếu bộ nhớ tạm đang chứa JSON `{...}`, hộp thoại sẽ tự điền sẵn; nếu không, dán thủ công vào ô nhập.
3. Bấm **`Khôi phục`**:
   - Hệ thống tự kiểm tra hợp lệ (`schemaVersion`, tọa độ 9 nút trong biên `0.01..0.99`, ngưỡng soi Q hợp lệ) và hỗ trợ tương thích ngược với chuỗi JSON thiếu trường tùy chọn.
   - Nếu chuỗi JSON bị lỗi cú pháp hoặc thiếu dấu ngoặc, app sẽ báo lỗi tiếng Việt rõ ràng và **không ghi đè** cấu hình hiện tại.
   - Khi khôi phục thành công, menu nổi đang chạy cũng sẽ tự nạp lại cấu hình mới ngay lập tức.

### C. Kiểm Tra Nhanh 1 Chạm Trước Khi Chạy (Pre-flight Self-Check)
- Trong tab **`Trang chủ`** bấm **`Kiểm tra nhanh trước khi chạy`** (hoặc bấm nút **`Kiểm tra`** ngay trên menu nổi) để rà soát đồng thời 5 hạng mục: **Hiển thị nổi**, **Trợ năng**, **Soi màu nút Q**, **Tọa độ 9 nút** (phát hiện nút lỗi hoặc đặt chồng lên nhau), và **Tối ưu hóa pin** cho treo máy 6–8 tiếng.

---

## 6. Hướng Dẫn Các Tính Năng Bảo Vệ & Tự Nhiên Khi Treo Máy Dài

1. **Thao tác tự nhiên (Humanized Input):**
   - Trong phần **`An toàn & Giả lập tự nhiên`** của menu nổi, bật **`Thao tác tự nhiên`** (mặc định Bật):
     - Mọi cú chạm/giữ tự cộng lệch ngẫu nhiên **±6–12px** quanh tâm nút (luôn kẹp chặt trong mép màn hình).
     - Thời lượng giữ và nghỉ tự dao động **±5%–12%**.
     - Đường kéo `Cần đi` tự tạo đường cong Bézier mượt qua nhiều điểm trung gian thay vì đường thẳng cứng.
2. **Bảo vệ Nhiệt độ & Pin (Thermal & Battery Watchdog):**
   - Bật **`Bảo vệ nhiệt & pin`** (mặc định `≥42°C / ≤15%`), có thể chọn nhanh ngưỡng nhiệt `40°C / 42°C / 45°C` và ngưỡng pin `10% / 15% / 20% / 25%`.
   - Không cần root; khi vượt ngưỡng, bot tự tạm dừng an toàn, nhả sạch cử chỉ và ghi rõ nhiệt độ/mức pin vào nhật ký 50 dòng.
3. **Bộ đếm Nhựa & Thống kê phiên treo:**
   - Trong tab **`Xả nhựa`** của menu nổi, bật **`Tự dừng theo Nhựa`**, chọn **`20 Nhựa`** (Nhựa Nguyên Chất) hoặc **`40 Nhựa`** (Nhựa Cô Đặc) rồi chọn tổng Nhựa hiện có (`80 / 120 / 160 / 200` hoặc `-20 / +20`) để bot tự tính đúng số lượt rồi dừng.
   - Thanh trạng thái menu nổi và màn hình **`Trang chủ`** hiển thị trực tiếp: thời gian chạy, số lượt, tỷ lệ nhận diện nút Q (`Q:%`), lượng Nhựa còn lại, nhiệt độ và phần trăm pin.
4. **Phím cứng Giảm âm lượng (`Vol-`) dừng khẩn cấp:**
   - Trong mục **`An toàn & Giả lập tự nhiên`**, có thể bật/tắt **`Phím Vol- khẩn cấp`** và chọn hành động **`Dừng hẳn`** hoặc **`Tạm dừng`** (ở chế độ `Tạm dừng`, bấm `Vol-` lần 1 sẽ tạm dừng giữ đúng bước combo, bấm lần 2 sẽ dừng hẳn). Khi bot đang nghỉ (`IDLE`), phím `Vol-` hoạt động điều chỉnh âm lượng hoàn toàn bình thường.
   - Toàn bộ cài đặt mới (Thao tác tự nhiên, Nhiệt độ/Pin, Nhựa, Phím `Vol-`) đều được lưu trong **JSON Export/Import** và tương thích ngược 100% với bản JSON cũ.

### C. Xuất & Đọc Báo Cáo Chẩn Đoán 50 Dòng (`Log 50`)
Khi mini-log 3 dòng trôi quá nhanh trong lúc đánh quái hoặc cần kiểm tra lại sau nhiều giờ treo máy:
1. Mở panel nổi → bấm nút **`Log 50`** ở góc dưới bên trái (hoặc **chạm trực tiếp vào khung Mini-Log 3 dòng**).
2. Toàn bộ báo cáo chẩn đoán tự động copy vào Clipboard theo mẫu:
   ```text
   === GenshinBot Diagnostic (50/50 dòng) ===
   Trạng thái: RUNNING | Chế độ: Bí cảnh (Mavuika)
   Lượt: 42 | Thời gian: 00:21:14 | Tự dừng: 120 phút
   Thống kê sự cố: Lag=2 | Retry=1 | Mất Trợ năng=0
   --- Log gần nhất ---
   [00:20:41] Bennett Q: Đầy (Màu nguyên tố, S=0.68)
   [00:20:43] Sang Citlali
   ...
   ```
3. Cách đọc nhanh 3 chỉ số đầu báo cáo:
   - **`Lag` tăng liên tục (>5 lần/10 phút):** Máy đang quá nhiệt/tụt FPS → hạ đồ họa game xuống Thấp/30FPS.
   - **`Retry` tăng liên tục:** Có popup/thông báo che màn hình hoặc cử chỉ bị hệ thống gián đoạn.
   - **`Mất Trợ năng > 0`:** Hãng máy đang siết chạy nền → kiểm tra lại mục Pin = *Không hạn chế* và khóa app trong đa nhiệm.

---

## 4. Chẩn Đoán Nhanh 30 Giây Khi Gặp Sự Cố

1. **Bot bấm lệch nút hoặc không đổi được nhân vật:**
   - Mở `Xem 9 nút` ngay trong màn hình chiến đấu (khi máy đang xoay ngang).
   - Chú ý trên máy **20:9 / 21:9**, vị trí nút `S1/S2/S3`, `Q`, `E`, `Đánh` bị đẩy vào trong do tai thỏ → dùng **`Chỉnh nút`** kéo lại đúng tâm rồi bấm **`Lưu`**.
2. **Nút Q đầy nhưng mini-log cứ báo `Chưa đầy (S=0.05 V=0.40)`:**
   - Giá trị `S` (độ bão hòa màu) quá thấp chứng tỏ chấm `Q` đang đặt lệch ra nền xám xung quanh nút Q → dùng `Chỉnh nút` chỉnh chấm `Q` vào chính giữa biểu tượng nguyên tố và kiểm tra lại bằng **`Test Q`**.
3. **Combo đang chạy bỗng đứng im và bong bóng hiện `||`:**
   - Mở panel đọc dòng cuối trong Mini-Log:
     - Nếu là `Mất Trợ năng` → bật lại Trợ năng & khóa app đa nhiệm.
     - Nếu là `Lỗi cảm ứng liên tiếp (4)` → kiểm tra xem máy có bị đơ khung hình, khóa màn hình, hoặc hiện thông báo pin yếu đè lên game không.
4. **Muốn dừng ngay lập tức khi bot đang thao tác liên tục:**
   - Bấm nút cứng **Giảm âm lượng (`Vol-`)** — không cần cố chạm vào bong bóng trên màn hình.
