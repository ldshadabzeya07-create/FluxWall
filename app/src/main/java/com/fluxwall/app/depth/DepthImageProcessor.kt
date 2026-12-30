package com.fluxwall.app.depth

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import com.fluxwall.app.data.PrefsManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

data class DepthProcessResult(
    val success: Boolean,
    val hasForegroundSubject: Boolean,
    val message: String
)

/**
 * Decodes a user-selected image URI, center-crops it to device aspect ratio for crisp 3D alignment,
 * saves filesDir/depth_bg.png, and runs on-device ML Kit Subject Segmentation to extract
 * filesDir/depth_fg.png with a safe fallback when no subject is detected.
 */
object DepthImageProcessor {

    suspend fun processPhoto(context: Context, uri: Uri): DepthProcessResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val prefs = PrefsManager(appContext)

        val decoded = decodeOrientedBitmap(appContext, uri)
            ?: return@withContext DepthProcessResult(
                success = false,
                hasForegroundSubject = false,
                message = "Could not decode selected photo."
            )

        val dm = appContext.resources.displayMetrics
        val targetWidth = dm.widthPixels.coerceIn(720, 1440)
        val targetHeight = dm.heightPixels.coerceIn(1280, 3200)

        val croppedBg = centerCropToTarget(decoded, targetWidth, targetHeight)
        if (croppedBg !== decoded) {
            decoded.recycle()
        }

        val bgSaved = savePngAtomically(croppedBg, prefs.depthBgFile())
        if (!bgSaved) {
            croppedBg.recycle()
            return@withContext DepthProcessResult(
                success = false,
                hasForegroundSubject = false,
                message = "Failed to save wallpaper background."
            )
        }

        val fgBitmap = runSubjectSegmentationSafe(croppedBg)
        croppedBg.recycle()

        val hasValidFg = fgBitmap != null && hasVisibleSubjectPixels(fgBitmap)
        if (hasValidFg && fgBitmap != null) {
            val fgSaved = savePngAtomically(fgBitmap, prefs.depthFgFile())
            fgBitmap.recycle()
            prefs.depthHasForeground = fgSaved
        } else {
            fgBitmap?.recycle()
            runCatching { prefs.depthFgFile().delete() }
            prefs.depthHasForeground = false
        }

        prefs.depthUpdatedAt = System.currentTimeMillis()
        appContext.sendBroadcast(
            Intent(PrefsManager.ACTION_DEPTH_UPDATED).setPackage(appContext.packageName)
        )

        val msg = if (prefs.depthHasForeground) {
            "3D foreground subject extracted"
        } else {
            "Photo ready (no distinct foreground cutout found; using clean clock layer)"
        }
        DepthProcessResult(
            success = true,
            hasForegroundSubject = prefs.depthHasForeground,
            message = msg
        )
    }

    private fun decodeOrientedBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width
                    val srcH = info.size.height
                    val maxDim = 2400
                    if (srcW > maxDim || srcH > maxDim) {
                        val scale = maxDim.toFloat() / max(srcW, srcH).toFloat()
                        decoder.setTargetSize(
                            (srcW * scale).roundToInt().coerceAtLeast(1),
                            (srcH * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                }.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                decodeLegacyBitmap(context, uri)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeLegacyBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > 2400 || boundsOpts.outHeight / sampleSize > 2400) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val orientation = resolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        }
        if (matrix.isIdentity) return raw
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun centerCropToTarget(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val output = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val scale = max(
            targetW.toFloat() / source.width.toFloat(),
            targetH.toFloat() / source.height.toFloat()
        )
        val dx = (targetW - source.width * scale) / 2f
        val dy = (targetH - source.height * scale) / 2f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return output
    }

    private suspend fun runSubjectSegmentationSafe(bitmap: Bitmap): Bitmap? {
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundBitmap()
            .build()
        val segmenter = SubjectSegmentation.getClient(options)
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            suspendCancellableCoroutine { cont ->
                segmenter.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) {
                            cont.resume(result.foregroundBitmap)
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) {
                            cont.resume(null)
                        }
                    }
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { segmenter.close() }
        }
    }

    private fun hasVisibleSubjectPixels(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val stepX = max(1, w / 48)
        val stepY = max(1, h / 64)
        var nonTransparentCount = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val alpha = (bitmap.getPixel(x, y) ushr 24) and 0xFF
                if (alpha > 24) {
                    nonTransparentCount++
                    if (nonTransparentCount >= 12) return true
                }
                x += stepX
            }
            y += stepY
        }
        return false
    }

    private fun savePngAtomically(bitmap: Bitmap, destination: File): Boolean {
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }
            if (destination.exists()) {
                destination.delete()
            }
            tmp.renameTo(destination)
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            false
        }
    }
}
