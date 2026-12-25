# Thư mục Model Cục Bộ (`app/src/main/assets/`)

Ứng dụng được thiết kế **tự động fallback an toàn** khi chưa có các file model nặng bên trong `assets/`, nên bạn có thể **build APK ngay trên GitHub Actions** mà không cần commit file lớn lên Git.

## Cách 1: Chọn trực tiếp trên điện thoại (Khuyên dùng - không cần build lại APK)
1. Chép file model vào bộ nhớ điện thoại (ví dụ thư mục `Downloads/`).
2. Mở ứng dụng **Chess GM Overlay** -> thẻ **Quản lý Model Cục bộ**.
3. Nhấn nút **Chọn file** tương ứng (sử dụng Storage Access Framework) để nhập model vào bộ nhớ nội bộ của ứng dụng.

## Cách 2: Đóng gói sẵn vào APK
Đặt các file sau trực tiếp vào thư mục `app/src/main/assets/`:

| Tên file | Định dạng / Tối ưu khuyên dùng | Chức năng |
|---|---|---|
| `board_classifier.tflite` | TensorFlow Lite **INT8** hoặc **FP16** (~1–4 MB), input `[1, H, W, 3]` (vd: `48x48` hoặc `64x64`), output `[1, 13]` | Phân loại 64 ô bàn cờ thành 13 lớp: `empty`, `P`, `N`, `B`, `R`, `Q`, `K`, `p`, `n`, `b`, `r`, `q`, `k` |
| `maia_elo_high.onnx` | ONNX **FP16 / INT8** (~5–25 MB) từ bộ Maia / LC0 | Dự đoán nước đi giống Đại kiện tướng con người nhất (mũi tên **Xanh lá**) |
| `stockfish` *(tùy chọn)* | Binary ARM64 Android PIE (Stockfish mobile) | Động cơ cờ vua UCI tối ưu (mũi tên **Xanh dương/Đỏ mờ**). Nếu không có, app tự dùng **Local Alpha-Beta Engine thuần Kotlin** tích hợp sẵn (giới hạn 1–2 thread, Hash 16–32MB, 300–500ms/nước). |

## Lưu ý thứ tự 13 nhãn đầu ra của `board_classifier.tflite`
```text
0: empty (ô trống)
1: P (Tốt Trắng)   2: N (Mã Trắng)   3: B (Tượng Trắng)
4: R (Xe Trắng)    5: Q (Hậu Trắng)  6: K (Vua Trắng)
7: p (Tốt Đen)     8: n (Mã Đen)     9: b (Tượng Đen)
10: r (Xe Đen)    11: q (Hậu Đen)   12: k (Vua Đen)
```

## Lưu ý hiệu năng máy tầm trung (4–6GB RAM)
- Không nén `.tflite`, `.onnx`, `.nnue`, `.bin` trong `build.gradle.kts` (`noCompress`) để Android mmap trực tiếp.
- `TflitePieceClassifier` tự động bật **XNNPACK delegate** với **2 threads**.
- `MaiaOnnxEngine` tự động cấu hình `intraOpNumThreads = 2`, `ExecutionMode.SEQUENTIAL`, `OptLevel.BASIC_OPT`.
- Ưu tiên mô hình lượng tử hóa **INT8** hoặc **FP16** để giảm nhiệt và tiết kiệm pin khi bật Auto-Watch.
