# Checklist Build & Test APK

1. Map toàn bộ file theo `6.1.map-to-android-tree.md` vào repo GitHub (nhớ có `gradlew` + `gradle/wrapper/`).
2. Push lên `main` hoặc chạy `workflow_dispatch` ở tab Actions -> tải `GenshinBot-APK`.
3. Cài APK lên máy Android -> bật quyền Overlay & Accessibility -> xác nhận `OK` trên `MainActivity`.
4. Thêm vài ảnh mẫu vào nguyên liệu / cây (nếu cần), bật bong bóng nổi -> kéo thử, chạm mở menu, bấm `RUN BOT`.