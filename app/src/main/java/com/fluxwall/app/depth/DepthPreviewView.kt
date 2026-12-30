package com.fluxwall.app.depth

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.fluxwall.app.data.DepthClockConfig
import com.fluxwall.app.data.PrefsManager

/**
 * Interactive 3D Depth preview view rendered with the exact same DepthClockRenderer
 * used by DepthClockWallpaperService, giving instant 60fps feedback before applying.
 */
class DepthPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val renderer = DepthClockRenderer()
    private val prefs = PrefsManager(context)

    private var bgBitmap: Bitmap? = null
    private var fgBitmap: Bitmap? = null
    private var currentConfig: DepthClockConfig = prefs.getDepthConfig()

    fun reloadAssets() {
        recycleAssets()
        val bgFile = prefs.depthBgFile()
        if (bgFile.exists() && bgFile.length() > 0L) {
            bgBitmap = decodeSampledBitmap(bgFile.absolutePath, 1080, 2200)
        }
        val fgFile = prefs.depthFgFile()
        if (prefs.depthHasForeground && fgFile.exists() && fgFile.length() > 0L) {
            fgBitmap = decodeSampledBitmap(fgFile.absolutePath, 1080, 2200)
        }
        currentConfig = prefs.getDepthConfig()
        invalidate()
    }

    fun updateConfig(config: DepthClockConfig) {
        currentConfig = config
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderer.draw(
            canvas = canvas,
            width = width,
            height = height,
            bgBitmap = bgBitmap,
            fgBitmap = fgBitmap,
            config = currentConfig
        )
    }

    override fun onDetachedFromWindow() {
        recycleAssets()
        super.onDetachedFromWindow()
    }

    private fun recycleAssets() {
        bgBitmap?.let { if (!it.isRecycled) it.recycle() }
        bgBitmap = null
        fgBitmap?.let { if (!it.isRecycled) it.recycle() }
        fgBitmap = null
    }

    private fun decodeSampledBitmap(path: String, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            var sample = 1
            while (opts.outWidth / sample > reqW * 2 || opts.outHeight / sample > reqH * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        } catch (_: Exception) {
            null
        }
    }
}
