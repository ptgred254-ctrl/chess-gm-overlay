package com.chessgm.overlay.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class LocalModelType(
    val fileName: String,
    val displayTitle: String,
    val extensionHint: String
) {
    BOARD_TFLITE("board_classifier.tflite", "TFLite Nhận diện quân cờ", ".tflite"),
    MAIA_ONNX("maia_elo_high.onnx", "Maia Chess (Human GM)", ".onnx"),
    STOCKFISH_BIN("stockfish", "Stockfish UCI (Tùy chọn)", "binary")
}

data class ModelSlotStatus(
    val type: LocalModelType,
    val file: File?,
    val originLabel: String, // "Bộ nhớ máy" / "Assets" / "Fallback"
    val sizeBytes: Long,
    val isReady: Boolean
)

/**
 * Quản lý nạp model động từ:
 * 1) Thư mục nội bộ (người dùng chọn qua Storage Access Framework -> không cần build lại APK)
 * 2) Thư mục assets/ đóng gói sẵn trong APK
 * 3) Chế độ Fallback nhẹ an toàn nếu chưa có file model.
 */
class ModelManager(private val context: Context) {
    private val tag = "ModelManager"
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    fun getStatus(type: LocalModelType): ModelSlotStatus {
        val internal = File(modelsDir, type.fileName)
        if (internal.exists() && internal.length() > 256) {
            return ModelSlotStatus(
                type = type,
                file = internal,
                originLabel = "Bộ nhớ máy (SAF)",
                sizeBytes = internal.length(),
                isReady = true
            )
        }

        // Kiểm tra file trong assets/
        val existsInAssets = try {
            context.assets.list("")?.contains(type.fileName) == true
        } catch (_: Exception) {
            false
        }
        if (existsInAssets) {
            // Sao chép 1 lần từ assets ra internal để ONNX/Stockfish/TFLite có File path thực
            val extracted = extractAssetOnce(type.fileName, internal)
            if (extracted != null && extracted.exists() && extracted.length() > 256) {
                return ModelSlotStatus(
                    type = type,
                    file = extracted,
                    originLabel = "Assets APK",
                    sizeBytes = extracted.length(),
                    isReady = true
                )
            }
        }

        return ModelSlotStatus(
            type = type,
            file = null,
            originLabel = "Fallback nhẹ",
            sizeBytes = 0L,
            isReady = false
        )
    }

    fun getAllStatuses(): List<ModelSlotStatus> = LocalModelType.entries.map { getStatus(it) }

    suspend fun importModelFromUri(type: LocalModelType, uri: Uri): Result<ModelSlotStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val target = File(modelsDir, type.fileName)
                val temp = File(modelsDir, "${type.fileName}.tmp")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(temp).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                } ?: error("Không mở được luồng đọc file từ SAF.")

                if (temp.length() < 256) {
                    temp.delete()
                    error("File model quá nhỏ hoặc rỗng.")
                }
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                if (type == LocalModelType.STOCKFISH_BIN) {
                    target.setExecutable(true, true)
                }
                Log.i(tag, "Đã nhập model ${type.fileName} (${target.length()} bytes)")
                getStatus(type)
            }
        }

    fun resetModel(type: LocalModelType) {
        val target = File(modelsDir, type.fileName)
        if (target.exists()) target.delete()
    }

    private fun extractAssetOnce(assetName: String, outFile: File): File? {
        return try {
            context.assets.open(assetName).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output, bufferSize = 16 * 1024)
                }
            }
            if (assetName == LocalModelType.STOCKFISH_BIN.fileName) {
                outFile.setExecutable(true, true)
            }
            outFile
        } catch (e: Exception) {
            Log.w(tag, "Không giải nén được asset $assetName: ${e.message}")
            null
        }
    }
}
