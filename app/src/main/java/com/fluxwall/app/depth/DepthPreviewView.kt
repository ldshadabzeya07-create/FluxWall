package com.fluxwall.app.depth

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.fluxwall.app.data.DepthClockConfig
import com.fluxwall.app.data.PrefsManager
import kotlin.math.abs

/**
 * Interactive 3D Depth preview view rendered with the exact same DepthClockRenderer
 * used by DepthClockWallpaperService, supporting direct finger-drag vertical clock positioning.
 */
class DepthPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val renderer = DepthClockRenderer()
    private val prefs = PrefsManager(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var bgBitmap: Bitmap? = null
    private var fgBitmap: Bitmap? = null
    private var currentConfig: DepthClockConfig = prefs.getDepthConfig()

    private var touchStartY = 0f
    private var dragStartVerticalPos = 0.24f
    private var isDragging = false

    var onVerticalDragListener: ((Float) -> Unit)? = null
    var onTapListener: (() -> Unit)? = null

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

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (height <= 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartY = event.y
                dragStartVerticalPos = currentConfig.verticalPos
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - touchStartY
                if (!isDragging && abs(dy) > touchSlop) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging) {
                    val deltaFraction = dy / height.toFloat()
                    val newPos = (dragStartVerticalPos + deltaFraction).coerceIn(0.06f, 0.62f)
                    currentConfig = currentConfig.copy(verticalPos = newPos)
                    invalidate()
                    onVerticalDragListener?.invoke(newPos)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isDragging) {
                    performClick()
                    onTapListener?.invoke()
                }
                isDragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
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
