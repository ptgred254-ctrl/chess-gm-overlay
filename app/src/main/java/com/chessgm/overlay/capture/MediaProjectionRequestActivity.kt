package com.chessgm.overlay.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.chessgm.overlay.AppRuntimeState

/**
 * Activity trong suốt siêu nhẹ dùng khi người dùng bấm Auto-Watch trực tiếp từ Nút nổi
 * nhưng chưa cấp quyền MediaProjection trước đó.
 */
class MediaProjectionRequestActivity : ComponentActivity() {
    private val launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AppRuntimeState.mediaProjectionResultCode = result.resultCode
            AppRuntimeState.mediaProjectionResultData = result.data
            val svcIntent = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START_CAPTURE
            }
            ContextCompat.startForegroundService(this, svcIntent)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        launcher.launch(mgr.createScreenCaptureIntent())
    }
}
