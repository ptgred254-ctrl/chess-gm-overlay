package com.chessgm.overlay.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chessgm.overlay.AppRuntimeState
import com.chessgm.overlay.R
import com.chessgm.overlay.engine.ChessAnalyzer
import com.chessgm.overlay.engine.LocalModelType
import com.chessgm.overlay.engine.ModelManager
import com.chessgm.overlay.overlay.FloatingOverlayController
import com.chessgm.overlay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service chuẩn Android 14–16 (foregroundServiceType="mediaProjection").
 * Chạy 100% offline, tối ưu nhẹ pin cho điện thoại tầm trung:
 * - Nhịp Auto-Watch mặc định 1.5s; nếu 15s không có nước mới và bật Tiết kiệm pin -> tự giãn lên 3.0s.
 * - Zero-waste pipeline: chỉ chạy TFLite / Maia / Stockfish khi ảnh thực sự thay đổi & ổn định ~0.5s.
 */
class CaptureService : Service(), FloatingOverlayController.Callbacks {

    companion object {
        const val ACTION_START_OVERLAY = "com.chessgm.overlay.ACTION_START_OVERLAY"
        const val ACTION_START_CAPTURE = "com.chessgm.overlay.ACTION_START_CAPTURE"
        const val ACTION_STOP_ALL = "com.chessgm.overlay.ACTION_STOP_ALL"
        const val ACTION_RELOAD_MODELS = "com.chessgm.overlay.ACTION_RELOAD_MODELS"
        const val ACTION_SET_BATTERY_SAVER = "com.chessgm.overlay.ACTION_SET_BATTERY_SAVER"
        const val EXTRA_BATTERY_SAVER = "extra_battery_saver"

        private const val CHANNEL_ID = "chess_gm_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        private const val ACTIVE_SCAN_INTERVAL_MS = 1500L
        private const val IDLE_SCAN_INTERVAL_MS = 3000L
        private const val IDLE_BACKOFF_AFTER_MS = 15_000L
    }

    private val tag = "CaptureService"
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var overlayController: FloatingOverlayController
    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var boardDetector: BoardDetector
    private lateinit var changeDetector: FrameChangeDetector
    private lateinit var classifier: TflitePieceClassifier
    private lateinit var analyzer: ChessAnalyzer
    private lateinit var modelManager: ModelManager

    private var autoWatchJob: Job? = null
    private var lastBoardChangeAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        overlayController = FloatingOverlayController(this, this)
        boardDetector = BoardDetector()
        changeDetector = FrameChangeDetector()
        classifier = TflitePieceClassifier()
        analyzer = ChessAnalyzer(this)
        modelManager = ModelManager(this)
        captureManager = ScreenCaptureManager(this) {
            serviceScope.launch {
                stopAutoWatchLoop()
                AppRuntimeState.clearMediaProjectionToken()
                AppRuntimeState.update {
                    it.copy(
                        isAutoWatchEnabled = false,
                        statusMessage = "MediaProjection đã ngừng"
                    )
                }
                syncOverlayUi()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OVERLAY -> {
                startForegroundWithType(hasProjection = false)
                showOverlayInternal()
            }
            ACTION_START_CAPTURE -> {
                startForegroundWithType(hasProjection = true)
                showOverlayInternal()
                val code = AppRuntimeState.mediaProjectionResultCode
                val data = AppRuntimeState.mediaProjectionResultData
                if (code == Activity.RESULT_OK && data != null) {
                    val ok = captureManager.start(code, data)
                    if (ok) {
                        startAutoWatchLoop()
                    } else {
                        AppRuntimeState.update { it.copy(statusMessage = "Không thể khởi chạy quay màn hình") }
                    }
                }
            }
            ACTION_RELOAD_MODELS -> {
                serviceScope.launch(Dispatchers.IO) {
                    classifier.loadModelIfNeeded(modelManager.getStatus(LocalModelType.BOARD_TFLITE).file)
                    changeDetector.forceNextTrigger()
                }
            }
            ACTION_SET_BATTERY_SAVER -> {
                val enabled = intent.getBooleanExtra(EXTRA_BATTERY_SAVER, true)
                AppRuntimeState.update { it.copy(isBatterySaverEnabled = enabled) }
            }
            ACTION_STOP_ALL -> {
                stopEverything()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startForegroundWithType(hasProjection: Boolean) {
        val notif = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val type = if (hasProjection || AppRuntimeState.hasMediaProjectionToken()) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                }
                if (type != 0) {
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, type)
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        } catch (e: Exception) {
            Log.e(tag, "Lỗi startForeground: ${e.message}")
            try { startForeground(NOTIFICATION_ID, notif) } catch (_: Exception) {}
        }
    }

    private fun showOverlayInternal() {
        try {
            overlayController.show()
            AppRuntimeState.update {
                it.copy(
                    isServiceRunning = true,
                    isOverlayVisible = true,
                    statusMessage = "Nút nổi đang hoạt động"
                )
            }
            syncOverlayUi()
        } catch (e: Exception) {
            Log.e(tag, "Không hiển thị được nút nổi: ${e.message}")
            Toast.makeText(this, "Cần cấp quyền vẽ đè màn hình (Overlay)", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onToggleAutoWatch() {
        val current = AppRuntimeState.status.value.isAutoWatchEnabled
        if (current) {
            stopAutoWatchLoop()
            overlayController.clearArrows()
            AppRuntimeState.update {
                it.copy(isAutoWatchEnabled = false, statusMessage = "Đã tạm dừng Auto-Watch")
            }
            syncOverlayUi()
        } else {
            if (captureManager.isActive) {
                startAutoWatchLoop()
            } else if (AppRuntimeState.hasMediaProjectionToken()) {
                startForegroundWithType(hasProjection = true)
                val ok = captureManager.start(
                    AppRuntimeState.mediaProjectionResultCode,
                    AppRuntimeState.mediaProjectionResultData!!
                )
                if (ok) startAutoWatchLoop() else launchProjectionPermissionProxy()
            } else {
                launchProjectionPermissionProxy()
            }
        }
    }

    private fun launchProjectionPermissionProxy() {
        val proxy = Intent(this, MediaProjectionRequestActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(proxy)
    }

    override fun onCopyFen() {
        val fen = AppRuntimeState.status.value.lastFen.ifBlank {
            com.chessgm.overlay.engine.ChessBoard.START_FEN
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Chess FEN", fen))
        Toast.makeText(this, "Đã copy FEN!", Toast.LENGTH_SHORT).show()
    }

    override fun onToggleTurn() {
        AppRuntimeState.update {
            it.copy(
                activeTurn = it.activeTurn.opposite(),
                statusMessage = "Đổi lượt sang ${it.activeTurn.opposite().labelVi}"
            )
        }
        changeDetector.forceNextTrigger()
        syncOverlayUi()
    }

    override fun onToggleArrows() {
        AppRuntimeState.update { it.copy(isArrowsVisible = !it.isArrowsVisible) }
        syncOverlayUi()
    }

    override fun onCloseOverlay() {
        stopEverything()
    }

    private fun startAutoWatchLoop() {
        stopAutoWatchLoop()
        changeDetector.reset()
        lastBoardChangeAtMs = System.currentTimeMillis()
        AppRuntimeState.update {
            it.copy(
                isAutoWatchEnabled = true,
                currentScanIntervalMs = ACTIVE_SCAN_INTERVAL_MS,
                statusMessage = "Auto-Watch đang quét bàn cờ..."
            )
        }
        syncOverlayUi()

        autoWatchJob = serviceScope.launch(Dispatchers.Default) {
            classifier.loadModelIfNeeded(modelManager.getStatus(LocalModelType.BOARD_TFLITE).file)

            while (isActive) {
                val now = System.currentTimeMillis()
                val frame = captureManager.acquireLatestFrame()
                if (frame != null) {
                    val boardRect = boardDetector.detectBoardRect(
                        frame.detectBitmap, frame.fullScreenW, frame.fullScreenH
                    )
                    val board384 = captureManager.cropBoardTo384(boardRect, frame)
                    if (board384 != null) {
                        val verdict = changeDetector.evaluateFrame(board384, now)
                        AppRuntimeState.update { it.copy(lastFrameDelta = verdict.deltaFromLastAnalyzed) }

                        if (verdict.shouldRunAi) {
                            lastBoardChangeAtMs = now
                            val stateSnap = AppRuntimeState.status.value
                            val cls = classifier.classifyBoardToFen(
                                board384 = board384,
                                activeTurn = stateSnap.activeTurn,
                                flippedToBlack = stateSnap.isBlackPerspective
                            )
                            val analysis = analyzer.analyzeFen(cls.fen, moveTimeMs = 400L)

                            AppRuntimeState.update {
                                it.copy(
                                    lastFen = analysis.fen,
                                    lastClassifierMode = cls.modeLabel,
                                    lastAnalysis = analysis,
                                    statusMessage = "GM: ${analysis.maiaMove.moveSan} | Engine: ${analysis.engineEval.bestMoveSan} (${analysis.totalMs}ms)"
                                )
                            }

                            launch(Dispatchers.Main.immediate) {
                                overlayController.updateBoardAndMoves(
                                    boardRect = boardRect,
                                    maiaMove = analysis.maiaMove.move,
                                    engineMove = analysis.engineEval.bestMove,
                                    showFrame = false
                                )
                                syncOverlayUi()
                            }
                        }
                    }
                }

                // Chu kỳ thích ứng tiết kiệm pin: 1.5s -> 3.0s sau 15 giây không có nước mới
                val batterySaver = AppRuntimeState.status.value.isBatterySaverEnabled
                val idleMs = System.currentTimeMillis() - lastBoardChangeAtMs
                val nextDelay = if (batterySaver && idleMs >= IDLE_BACKOFF_AFTER_MS) {
                    IDLE_SCAN_INTERVAL_MS
                } else {
                    ACTIVE_SCAN_INTERVAL_MS
                }
                AppRuntimeState.update { it.copy(currentScanIntervalMs = nextDelay) }
                delay(nextDelay)
            }
        }
    }

    private fun stopAutoWatchLoop() {
        autoWatchJob?.cancel()
        autoWatchJob = null
    }

    private fun syncOverlayUi() {
        val st = AppRuntimeState.status.value
        overlayController.updateStateUi(
            autoWatchOn = st.isAutoWatchEnabled,
            activeTurn = st.activeTurn,
            arrowsVisible = st.isArrowsVisible,
            isBlackPerspective = st.isBlackPerspective
        )
    }

    private fun stopEverything() {
        stopAutoWatchLoop()
        captureManager.stop()
        overlayController.hide()
        classifier.release()
        analyzer.release()
        AppRuntimeState.update {
            it.copy(
                isServiceRunning = false,
                isOverlayVisible = false,
                isAutoWatchEnabled = false,
                statusMessage = "Đã dừng dịch vụ"
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Chess GM Overlay Offline",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Thông báo dịch vụ nền quét bàn cờ và vẽ mũi tên gợi ý offline"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureService::class.java).apply { action = ACTION_STOP_ALL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_chess_knight)
            .setContentTitle("Chess GM Overlay (100% Offline)")
            .setContentText("Đang chạy chế độ tiết kiệm pin cho máy tầm trung")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "Dừng hẳn", stopIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAutoWatchLoop()
        captureManager.stop()
        overlayController.hide()
        classifier.release()
        analyzer.release()
        serviceScope.cancel()
        super.onDestroy()
    }
}
