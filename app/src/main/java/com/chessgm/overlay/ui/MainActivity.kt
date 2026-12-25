package com.chessgm.overlay.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chessgm.overlay.AppRuntimeState
import com.chessgm.overlay.capture.CaptureService
import com.chessgm.overlay.databinding.ActivityMainBinding
import com.chessgm.overlay.engine.ChessAnalyzer
import com.chessgm.overlay.engine.DemoPosition
import com.chessgm.overlay.engine.FamousPositions
import com.chessgm.overlay.engine.LocalModelType
import com.chessgm.overlay.engine.ModelManager
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var modelManager: ModelManager
    private lateinit var demoAnalyzer: ChessAnalyzer

    private var currentDemo: DemoPosition = FamousPositions.ALL[0]
    private var pendingModelType: LocalModelType? = null
    private var ignoreOverlaySwitchEvent = false

    private val overlaySettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissionUi()
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Không bắt buộc cứng, vẫn tiếp tục hoạt động
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AppRuntimeState.mediaProjectionResultCode = result.resultCode
            AppRuntimeState.mediaProjectionResultData = result.data
            refreshPermissionUi()
            if (Settings.canDrawOverlays(this)) {
                sendServiceAction(CaptureService.ACTION_START_CAPTURE)
            }
            Toast.makeText(this, "Đã cấp quyền quay màn hình (MediaProjection).", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Bạn đã hủy cấp quyền quay màn hình.", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val type = pendingModelType ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            Toast.makeText(this@MainActivity, "Đang nhập ${type.fileName}...", Toast.LENGTH_SHORT).show()
            val res = modelManager.importModelFromUri(type, uri)
            res.onSuccess {
                refreshModelStatusUi()
                sendServiceAction(CaptureService.ACTION_RELOAD_MODELS)
                Toast.makeText(
                    this@MainActivity,
                    "Đã nạp thành công ${type.fileName} (${formatSize(it.sizeBytes)})",
                    Toast.LENGTH_SHORT
                ).show()
                runDemoAnalysis(currentDemo)
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Không nạp được model: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        modelManager = ModelManager(this)
        demoAnalyzer = ChessAnalyzer(this)

        requestNotificationPermissionIfNeeded()
        setupClickListeners()
        observeRuntimeState()
        refreshPermissionUi()
        refreshModelStatusUi()

        // Căn giữa bàn cờ vuông trong container và chạy phân tích demo đầu tiên
        binding.demoBoardView.layoutParams = (binding.demoBoardView.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.CENTER
        }
        binding.demoBoardView.post {
            syncDemoArrowFrame()
            selectDemo(0)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionUi()
        refreshModelStatusUi()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupClickListeners() {
        binding.btnGrantOverlay.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                overlaySettingsLauncher.launch(intent)
            } else {
                Toast.makeText(this, "Đã có quyền Overlay.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnGrantCapture.setOnClickListener {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
        }

        binding.switchFloatingOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (ignoreOverlaySwitchEvent) return@setOnCheckedChangeListener
            if (isChecked) {
                if (!Settings.canDrawOverlays(this)) {
                    ignoreOverlaySwitchEvent = true
                    binding.switchFloatingOverlay.isChecked = false
                    ignoreOverlaySwitchEvent = false
                    Toast.makeText(this, "Hãy cấp quyền Vẽ đè màn hình (Overlay) trước.", Toast.LENGTH_SHORT).show()
                    binding.btnGrantOverlay.performClick()
                    return@setOnCheckedChangeListener
                }
                if (AppRuntimeState.hasMediaProjectionToken()) {
                    sendServiceAction(CaptureService.ACTION_START_CAPTURE)
                } else {
                    sendServiceAction(CaptureService.ACTION_START_OVERLAY)
                }
            } else {
                sendServiceAction(CaptureService.ACTION_STOP_ALL)
            }
        }

        binding.switchBatterySaver.setOnCheckedChangeListener { _, isChecked ->
            AppRuntimeState.update { it.copy(isBatterySaverEnabled = isChecked) }
            val intent = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_SET_BATTERY_SAVER
                putExtra(CaptureService.EXTRA_BATTERY_SAVER, isChecked)
            }
            if (AppRuntimeState.status.value.isServiceRunning) {
                startService(intent)
            }
        }

        binding.btnPickTflite.setOnClickListener { launchModelPicker(LocalModelType.BOARD_TFLITE) }
        binding.btnPickMaia.setOnClickListener { launchModelPicker(LocalModelType.MAIA_ONNX) }
        binding.btnPickStockfish.setOnClickListener { launchModelPicker(LocalModelType.STOCKFISH_BIN) }

        binding.btnDemo1.setOnClickListener { selectDemo(0) }
        binding.btnDemo2.setOnClickListener { selectDemo(1) }
        binding.btnDemo3.setOnClickListener { selectDemo(2) }

        binding.btnDemoCopyFen.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Chess FEN", currentDemo.fen))
            Toast.makeText(this, "Đã copy FEN thế cờ Demo!", Toast.LENGTH_SHORT).show()
        }

        binding.btnDemoReanalyze.setOnClickListener {
            runDemoAnalysis(currentDemo)
        }
    }

    private fun launchModelPicker(type: LocalModelType) {
        pendingModelType = type
        pickModelLauncher.launch(arrayOf("*/*"))
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, CaptureService::class.java).apply { this.action = action }
        if (action == CaptureService.ACTION_STOP_ALL || action == CaptureService.ACTION_RELOAD_MODELS) {
            startService(intent)
        } else {
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private fun observeRuntimeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppRuntimeState.status.collect { st ->
                    ignoreOverlaySwitchEvent = true
                    binding.switchFloatingOverlay.isChecked = st.isOverlayVisible
                    ignoreOverlaySwitchEvent = false

                    val rt = Runtime.getRuntime()
                    val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
                    val intervalSec = String.format(Locale.US, "%.1fs", st.currentScanIntervalMs / 1000f)
                    binding.tvLiveRuntime.text =
                        "${st.statusMessage} • Chu kỳ $intervalSec • Δ=${String.format(Locale.US, "%.3f", st.lastFrameDelta)} • RAM ${usedMb}MB"
                }
            }
        }
    }

    private fun refreshPermissionUi() {
        val hasOverlay = Settings.canDrawOverlays(this)
        binding.tvOverlayPermStatus.text = if (hasOverlay) "Đã cấp quyền" else "Chưa cấp quyền"
        binding.tvOverlayPermStatus.setTextColor(
            ContextCompat.getColor(this, if (hasOverlay) com.chessgm.overlay.R.color.accent_green else com.chessgm.overlay.R.color.accent_amber)
        )
        binding.btnGrantOverlay.isEnabled = !hasOverlay

        val hasCap = AppRuntimeState.hasMediaProjectionToken()
        binding.tvCapturePermStatus.text = if (hasCap) "Đã sẵn sàng phiên quay màn hình" else "Sẽ hỏi khi bật Auto-Watch"
        binding.tvCapturePermStatus.setTextColor(
            ContextCompat.getColor(this, if (hasCap) com.chessgm.overlay.R.color.accent_green else com.chessgm.overlay.R.color.text_secondary)
        )
    }

    private fun refreshModelStatusUi() {
        val tfl = modelManager.getStatus(LocalModelType.BOARD_TFLITE)
        binding.tvModelTfliteStatus.text = if (tfl.isReady) {
            "Đã nạp: ${tfl.originLabel} (${formatSize(tfl.sizeBytes)})"
        } else {
            "Fallback nhẹ (Chưa nạp .tflite)"
        }
        binding.tvModelTfliteStatus.setTextColor(
            ContextCompat.getColor(this, if (tfl.isReady) com.chessgm.overlay.R.color.accent_green else com.chessgm.overlay.R.color.accent_amber)
        )

        val maia = modelManager.getStatus(LocalModelType.MAIA_ONNX)
        binding.tvModelMaiaStatus.text = if (maia.isReady) {
            "Đã nạp: ${maia.originLabel} (${formatSize(maia.sizeBytes)})"
        } else {
            "GM Style Fallback (Chưa nạp .onnx)"
        }
        binding.tvModelMaiaStatus.setTextColor(
            ContextCompat.getColor(this, if (maia.isReady) com.chessgm.overlay.R.color.accent_green else com.chessgm.overlay.R.color.accent_amber)
        )

        val sf = modelManager.getStatus(LocalModelType.STOCKFISH_BIN)
        binding.tvModelStockfishStatus.text = if (sf.isReady) {
            "Đã nạp Stockfish: ${sf.originLabel} (${formatSize(sf.sizeBytes)})"
        } else {
            "Local Alpha-Beta Kotlin (16MB / ~400ms)"
        }
    }

    private fun selectDemo(index: Int) {
        currentDemo = FamousPositions.ALL[index.coerceIn(0, FamousPositions.ALL.lastIndex)]
        binding.tvDemoTitle.text = "${currentDemo.title} — ${currentDemo.subtitle}"
        binding.demoBoardView.setFen(currentDemo.fen)
        syncDemoArrowFrame()
        runDemoAnalysis(currentDemo)
    }

    private fun syncDemoArrowFrame() {
        val bw = binding.demoBoardView.width.toFloat()
        val bh = binding.demoBoardView.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val left = binding.demoBoardView.left.toFloat()
        val top = binding.demoBoardView.top.toFloat()
        binding.demoArrowOverlay.setBoardFrame(RectF(left, top, left + bw, top + bh), showFrame = false)
    }

    private fun runDemoAnalysis(demo: DemoPosition) {
        binding.tvMaiaMoveInfo.text = "● Xanh lá (GM Human / Maia): Đang tính offline..."
        binding.tvEngineMoveInfo.text = "● Xanh dương (Engine tối ưu): Đang tính offline..."
        binding.tvCplAndPv.text = demo.note

        lifecycleScope.launch {
            val result = demoAnalyzer.analyzeFen(demo.fen, moveTimeMs = 400L)
            syncDemoArrowFrame()
            binding.demoArrowOverlay.setMoves(
                maia = result.maiaMove.move,
                engine = result.engineEval.bestMove,
                animate = true
            )

            binding.demoEvalBar.setEvalCpWhite(result.engineEval.scoreCpWhite, animate = true)
            binding.tvEvalScore.text = formatScore(result.engineEval.scoreCpWhite, result.engineEval.mateIn)

            val confPct = (result.maiaMove.confidence * 100).toInt()
            binding.tvMaiaMoveInfo.text =
                "● Xanh lá (GM / Maia): ${result.maiaMove.moveSan} ($confPct%) • ${result.maiaMove.sourceName}"
            binding.tvEngineMoveInfo.text =
                "● Xanh dương (Engine): ${result.engineEval.bestMoveSan} (d${result.engineEval.depth}, ${result.engineEval.elapsedMs}ms) • ${result.engineEval.sourceName}"
            binding.tvCplAndPv.text =
                "CPL: ${result.centipawnLoss} cp | PV: ${result.engineEval.pvLine.ifBlank { "-" }}"
        }
    }

    private fun formatScore(cpWhite: Int, mateIn: Int?): String {
        if (mateIn != null) {
            return if (mateIn >= 0) "+M$mateIn" else "-M${kotlin.math.abs(mateIn)}"
        }
        val pawns = cpWhite / 100.0
        return String.format(Locale.US, "%+.2f", pawns)
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            "${(bytes / 1024).coerceAtLeast(1)} KB"
        }
    }

    override fun onDestroy() {
        demoAnalyzer.release()
        super.onDestroy()
    }
}
