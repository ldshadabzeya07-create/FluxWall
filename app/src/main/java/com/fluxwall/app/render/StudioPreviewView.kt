package com.fluxwall.app.render

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import com.fluxwall.app.data.StudioConfig
import com.fluxwall.app.data.StudioMode
import com.fluxwall.app.data.StudioPrefs
import kotlin.math.abs
import kotlin.math.max

/**
 * Unified 9:16 interactive preview canvas for all 3 AuraWall Studio modes:
 *   - PHOTO_DEPTH: 3-layer photo + 7-style ClockRenderer + unlock anim + parallax demo
 *   - VIDEO_CLOCK: transparent ClockRenderer overlay composited over live TextureView video
 *   - BLACK_HOLE: procedural rotating Black Hole + ClockRenderer + live Battery %
 * Supports direct finger-drag X/Y positioning across all modes.
 */
class StudioPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val prefs = StudioPrefs(context)
    private val clockRenderer = ClockRenderer()
    private val blackHoleScene = BlackHoleScene()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private val batteryManager by lazy {
        context.applicationContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    }

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fallbackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawMatrix = Matrix()

    private var bgBitmap: Bitmap? = null
    private var fgBitmap: Bitmap? = null
    private var config: StudioConfig = prefs.getConfig()

    private var animProgress = 1f
    private var unlockAnimator: ValueAnimator? = null
    private var orbitalPhaseDeg = 0f
    private var loopRunning = false

    private var touchStartX = 0f
    private var touchStartY = 0f
    private var dragStartPosX = 0.5f
    private var dragStartPosY = 0.26f
    private var isDragging = false

    var onPositionDragged: ((Float, Float) -> Unit)? = null
    var onTapWhenEmpty: (() -> Unit)? = null

    private val blackHoleTickRunnable = object : Runnable {
        override fun run() {
            if (!loopRunning || config.mode != StudioMode.BLACK_HOLE) {
                loopRunning = false
                return
            }
            orbitalPhaseDeg = (orbitalPhaseDeg + 0.7f) % 360f
            invalidate()
            mainHandler.postDelayed(this, 30L)
        }
    }

    fun reloadDepthAssets() {
        recycleAssets()
        val bgFile = prefs.depthBgFile()
        if (bgFile.exists() && bgFile.length() > 0L) {
            bgBitmap = decodeSampledBitmap(bgFile.absolutePath, 1080, 1920)
        }
        val fgFile = prefs.depthFgFile()
        if (prefs.depthHasForeground && fgFile.exists() && fgFile.length() > 0L) {
            fgBitmap = decodeSampledBitmap(fgFile.absolutePath, 1080, 1920)
        }
        updateConfig(prefs.getConfig())
    }

    fun updateConfig(newConfig: StudioConfig) {
        config = newConfig
        if (newConfig.mode == StudioMode.BLACK_HOLE) {
            startBlackHoleLoop()
        } else {
            stopBlackHoleLoop()
        }
        invalidate()
    }

    fun playUnlockAnimationPreview() {
        unlockAnimator?.cancel()
        if (!config.unlockAnimEnabled) {
            animProgress = 1f
            invalidate()
            return
        }
        val durationMs = (560f / config.unlockAnimSpeed).toLong().coerceIn(240L, 1200L)
        animProgress = 0f
        unlockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                animProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun startBlackHoleLoop() {
        if (config.mode == StudioMode.BLACK_HOLE && !loopRunning) {
            loopRunning = true
            mainHandler.post(blackHoleTickRunnable)
        }
    }

    fun stopBlackHoleLoop() {
        loopRunning = false
        mainHandler.removeCallbacks(blackHoleTickRunnable)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.y
                dragStartPosX = config.posX
                dragStartPosY = config.posY
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - touchStartX
                val dy = event.y - touchStartY
                if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging) {
                    val newX = (dragStartPosX + dx / (width * 0.72f)).coerceIn(0f, 1f)
                    val newY = (dragStartPosY + dy / (height * 0.72f)).coerceIn(0f, 1f)
                    config = config.copy(posX = newX, posY = newY)
                    invalidate()
                    onPositionDragged?.invoke(newX, newY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!isDragging) {
                    performClick()
                    onTapWhenEmpty?.invoke()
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
        if (width <= 0 || height <= 0) return

        val battery = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 85
        }.getOrDefault(85)

        when (config.mode) {
            StudioMode.PHOTO_DEPTH -> {
                val bg = bgBitmap
                if (bg != null && !bg.isRecycled) {
                    drawCenterCropped(canvas, bg, width, height)
                } else {
                    drawFallbackBackdrop(canvas, width, height)
                }
                clockRenderer.draw(
                    canvas = canvas,
                    width = width,
                    height = height,
                    config = config,
                    animProgress = animProgress,
                    batteryPercent = battery
                )
                val fg = fgBitmap
                if (fg != null && !fg.isRecycled) {
                    drawCenterCropped(canvas, fg, width, height)
                }
            }
            StudioMode.VIDEO_CLOCK -> {
                if (config.videoClockOverlayEnabled) {
                    clockRenderer.draw(
                        canvas = canvas,
                        width = width,
                        height = height,
                        config = config,
                        animProgress = animProgress,
                        batteryPercent = battery
                    )
                }
            }
            StudioMode.BLACK_HOLE -> {
                val bhX = width * (0.14f + 0.72f * config.posX)
                val bhY = height * (0.12f + 0.72f * config.posY)
                blackHoleScene.draw(canvas, width, height, bhX, bhY, orbitalPhaseDeg)
                clockRenderer.draw(
                    canvas = canvas,
                    width = width,
                    height = height,
                    config = config,
                    overrideStyle = config.blackHoleStyle,
                    animProgress = animProgress,
                    orbitalPhaseDeg = orbitalPhaseDeg,
                    batteryPercent = battery
                )
            }
        }
    }

    override fun onDetachedFromWindow() {
        stopBlackHoleLoop()
        unlockAnimator?.cancel()
        unlockAnimator = null
        recycleAssets()
        super.onDetachedFromWindow()
    }

    private fun drawCenterCropped(canvas: Canvas, bitmap: Bitmap, targetW: Int, targetH: Int) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = max(targetW / bw, targetH / bh)
        val dx = (targetW - bw * scale) / 2f
        val dy = (targetH - bh * scale) / 2f
        drawMatrix.reset()
        drawMatrix.setScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bitmap, drawMatrix, bitmapPaint)
    }

    private fun drawFallbackBackdrop(canvas: Canvas, width: Int, height: Int) {
        fallbackBgPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            intArrayOf(0xFF04060C.toInt(), 0xFF0D1322.toInt(), 0xFF05070D.toInt()),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackBgPaint)
        fallbackGlowPaint.shader = RadialGradient(
            width * 0.5f, height * 0.42f, width * 0.72f,
            intArrayOf(0x4400E5FF, 0x186366F1, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackGlowPaint)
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
