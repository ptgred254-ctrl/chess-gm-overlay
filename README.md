# Chess GM Overlay (Android • 100% Offline)

Ứng dụng Android (Kotlin + Gradle) phục vụ đồ án thí nghiệm AI cờ vua: **Nút hỗ trợ nổi tự động quét bàn cờ 2D thời gian thực & vẽ 2 mũi tên gợi ý nước đi mô phỏng Đại kiện tướng (Human-like GM)** — chạy **100% offline**, **không yêu cầu quyền `INTERNET`**, tối ưu nhẹ mượt cho điện thoại tầm trung (**4–6GB RAM**, hạn chế nóng máy và hao pin).

## Kiến trúc package (`app/src/main/java/com/chessgm/overlay/`)
- `overlay/`
  - `DualArrowOverlayView.kt`: Lớp phủ Canvas trong suốt (`FLAG_NOT_TOUCHABLE` & `FLAG_NOT_FOCUSABLE`), tăng tốc phần cứng, hiệu ứng trượt mượt (`ValueAnimator` / Lerp) vẽ **2 mũi tên**: Xanh lá nét rõ (Maia / Human GM) & Xanh dương mờ nét mảnh (Stockfish / Engine tối ưu).
  - `FloatingOverlayController.kt`: Nút nổi tròn bán trong suốt kéo thả tự do + menu gọn (*Auto-Watch*, *Copy FEN*, *Đổi lượt*, *Ẩn/Hiện mũi tên*, *Đóng*).
- `capture/`
  - `ScreenCaptureManager.kt`: `MediaProjection API` chuẩn Android 14–16 (có `MediaProjection.Callback`), tái sử dụng cố định `Bitmap` đệm, `image.close()` ngay lập tức.
  - `BoardDetector.kt`: Tự phát hiện khung bàn cờ 8×8 không cần căn chỉnh thủ công, cắt phẳng `384x384px`.
  - `FrameChangeDetector.kt`: **Zero-waste Pipeline** — thu nhỏ lưới 32×32, chỉ chạy AI khi bàn cờ thực sự thay đổi và ổn định ~0.5 giây (**Temporal Smoothing**).
  - `TflitePieceClassifier.kt`: Phân loại 64 ô thành 13 lớp (`empty` + 12 quân) bằng **TensorFlow Lite XNNPACK (2 threads)** hỗ trợ **INT8 / FP16**; tự fallback an toàn khi chưa có file model.
  - `CaptureService.kt`: Foreground Service (`foregroundServiceType="mediaProjection"`), nhịp Auto-Watch thích ứng **1.5s → 3.0s** sau 15 giây không đổi nước khi bật Tiết kiệm pin.
- `engine/`
  - `ChessBoard.kt`: Luật cờ vua đầy đủ (FEN, Zobrist hash, nhập thành, en passant, phong cấp, SAN).
  - `LocalSearchEngine.kt`: Động cơ Alpha-Beta thuần Kotlin tích hợp sẵn (Quiescence + Tapered Evaluation + Transposition Table **16MB** + ngân sách **300–500ms/nước**).
  - `StockfishUciBridge.kt`: Cầu nối tùy chọn cho binary `stockfish` cục bộ (`Threads=2`, `Hash=32MB`, `movetime=400ms`), tự fallback về `LocalSearchEngine`.
  - `MaiaOnnxEngine.kt`: ONNX Runtime Android (`intraOpNumThreads=2`, `ExecutionMode.SEQUENTIAL`, `OptLevel.BASIC_OPT`), tự fallback sang *GM Style Heuristic* khi chưa nạp `.onnx`.
  - `ModelManager.kt`: Quản lý nạp model động từ bộ nhớ máy (**SAF**) hoặc `assets/`.
  - `ChessAnalyzer.kt`: Điều phối phân tích trên `Dispatchers.Default` và tính **Centipawn Loss (CPL)**.
- `ui/`
  - `MainActivity.kt`, `DemoChessBoardView.kt`, `EvalBarView.kt`: Giao diện Dark Mode nhẹ với 4 thẻ: Cấp quyền nhanh, Điều khiển nút nổi & Pin, Quản lý model cục bộ, và **Chế độ Demo offline (3 thế cờ nổi tiếng)**.

## Build APK tự động qua GitHub Actions
Đẩy mã nguồn lên GitHub (nhánh `main` hoặc `master`), workflow `.github/workflows/build-apk.yml` sẽ tự động chạy:
1. `gradle testDebugUnitTest`
2. `gradle assembleDebug`
3. Xuất artifact **`ChessGMOverlay-debug-apk`** (`ChessGMOverlay-debug.apk`) tải trực tiếp về điện thoại Android (Android 8.0 – 16).

Xem thêm hướng dẫn nạp model nhẹ **FP16/INT8** tại [`app/src/main/assets/README.md`](app/src/main/assets/README.md).
