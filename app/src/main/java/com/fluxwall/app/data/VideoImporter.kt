package com.fluxwall.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class VideoImportResult(
    val success: Boolean,
    val sizeBytes: Long = 0L,
    val message: String
)

/**
 * Copies a user-picked video URI into app-private storage (filesDir/active_video.mp4)
 * atomically so the live wallpaper keeps playing even if the original file is deleted.
 */
object VideoImporter {

    suspend fun importVideo(context: Context, uri: Uri): VideoImportResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)
        val destFile = prefs.activeVideoFile()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")

        try {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: return@withContext VideoImportResult(false, 0L, "Unable to open selected video.")

            input.use { src ->
                FileOutputStream(tmpFile).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    while (src.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                    out.fd.sync()
                }
            }

            if (tmpFile.length() == 0L) {
                runCatching { tmpFile.delete() }
                return@withContext VideoImportResult(false, 0L, "Selected video file is empty.")
            }

            if (destFile.exists()) {
                destFile.delete()
            }
            if (!tmpFile.renameTo(destFile)) {
                runCatching { tmpFile.delete() }
                return@withContext VideoImportResult(false, 0L, "Could not save video privately.")
            }

            prefs.videoUpdatedAt = System.currentTimeMillis()
            appContext.sendBroadcast(
                Intent(PrefsManager.ACTION_VIDEO_UPDATED).setPackage(appContext.packageName)
            )

            VideoImportResult(
                success = true,
                sizeBytes = destFile.length(),
                message = "Video saved privately (${formatMb(destFile.length())})"
            )
        } catch (_: Exception) {
            runCatching { tmpFile.delete() }
            VideoImportResult(false, 0L, "Failed to import video.")
        }
    }

    fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.1f MB", mb)
    }
}
