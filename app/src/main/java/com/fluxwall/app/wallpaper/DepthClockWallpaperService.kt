package com.fluxwall.app.wallpaper

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.fluxwall.app.data.StudioPrefs
import com.fluxwall.app.render.ClockRenderer
import kotlin.math.abs
import kotlin.math.max

/**
 * 3D Depth Photo Live Wallpaper service:
 *   1) Background photo (depth_bg.png) with subtle parallax overscan
 *   2) 7-style vector ClockRenderer with Unlock Clock Animation
 *   3) Foreground ML Kit cutout (depth_fg.png) over the clock for 3D depth
 * Battery-safe: sensors & animators unregister immediately when invisible.
 */
class DepthClockWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = DepthEngine()

    inner class DepthEngine : Engine(),
        SharedPreferences.OnSharedPreferenceChangeListener,
        SensorEventListener {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val studioPrefs by lazy { StudioPrefs(applicationContext) }
        private val sensorManager by lazy {
            applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        }
        private val batteryManager by lazy {
            applicationContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        }
        private val clockRenderer = ClockRenderer()

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val fallbackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val drawMatrix = Matrix()

        private var bgBitmap: Bitmap? = null
        private var fgBitmap: Bitmap? = null
        private var loadedStamp = -1L

        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var isEngineVisible = false
        private var sensorRegistered = false

        private var animProgress = 1f
        private var unlockAnimator: ValueAnimator? = null

        private var targetParallaxX = 0f
        private var targetParallaxY = 0f
        private var currentParallaxX = 0f
        private var currentParallaxY = 0f
        private var lastSensorTimestampNs = 0L
        private var maxParallaxPx = 28f
        private var parallaxLoopScheduled = false

        private val parallaxFrameRunnable = object : Runnable {
            override fun run() {
                parallaxLoopScheduled = false
                if (!isEngineVisible) return
                // Spring decay target back toward center smoothly
                targetParallaxX *= 0.96f
                targetParallaxY *= 0.96f
                currentParallaxX += (targetParallaxX - currentParallaxX) * 0.22f
                currentParallaxY += (targetParallaxY - currentParallaxY) * 0.22f
                drawFrame()

                val stillMoving = abs(targetParallaxX - currentParallaxX) > 0.2f ||
                    abs(targetParallaxY - currentParallaxY) > 0.2f ||
                    abs(currentParallaxX) > 0.25f ||
                    abs(currentParallaxY) > 0.25f
                if (stillMoving && studioPrefs.gyroParallaxEnabled) {
                    scheduleParallaxFrame()
                } else {
                    currentParallaxX = 0f
                    currentParallaxY = 0f
                }
            }
        }

        private val eventReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                runCatching {
                    when (intent?.action) {
                        Intent.ACTION_TIME_TICK,
                        Intent.ACTION_TIME_CHANGED,
                        Intent.ACTION_TIMEZONE_CHANGED -> {
                            if (isEngineVisible) drawFrame()
                        }
                        Intent.ACTION_USER_PRESENT,
                        Intent.ACTION_SCREEN_ON -> {
                            if (isEngineVisible) triggerUnlockAnimation()
                        }
                        StudioPrefs.ACTION_DEPTH_UPDATED -> {
                            reloadBitmapsIfNeeded(force = true)
                            if (isEngineVisible) drawFrame()
                        }
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            maxParallaxPx = 12f * applicationContext.resources.displayMetrics.density
            studioPrefs.prefs.registerOnSharedPreferenceChangeListener(this)

            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(StudioPrefs.ACTION_DEPTH_UPDATED)
            }
            ContextCompat.registerReceiver(
                applicationContext,
                eventReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            reloadBitmapsIfNeeded(force = true)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            val rect = holder.surfaceFrame
            surfaceWidth = rect.width()
            surfaceHeight = rect.height()
            reloadBitmapsIfNeeded(force = false)
            drawFrame()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceWidth = width
            surfaceHeight = height
            drawFrame()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isEngineVisible = visible
            if (visible) {
                reloadBitmapsIfNeeded(force = false)
                updateGyroRegistration()
                triggerUnlockAnimation()
            } else {
                stopActiveAnimationsAndSensors()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            stopActiveAnimationsAndSensors()
            surfaceWidth = 0
            surfaceHeight = 0
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            stopActiveAnimationsAndSensors()
            runCatching { studioPrefs.prefs.unregisterOnSharedPreferenceChangeListener(this) }
            runCatching { applicationContext.unregisterReceiver(eventReceiver) }
            recycleBitmaps()
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            if (key == StudioPrefs.KEY_DEPTH_UPDATED_AT) {
                reloadBitmapsIfNeeded(force = true)
            }
            if (key == StudioPrefs.KEY_GYRO_PARALLAX) {
                updateGyroRegistration()
            }
            if (isEngineVisible) {
                drawFrame()
            }
        }

        override fun onSensorChanged(event: SensorEvent?) {
            if (event == null || !isEngineVisible || !studioPrefs.gyroParallaxEnabled) return
            try {
                if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                    if (lastSensorTimestampNs != 0L) {
                        val dt = ((event.timestamp - lastSensorTimestampNs) / 1_000_000_000f).coerceIn(0f, 0.1f)
                        val vx = event.values[1]
                        val vy = event.values[0]
                        targetParallaxX = (targetParallaxX + vx * maxParallaxPx * dt * 2.4f)
                            .coerceIn(-maxParallaxPx, maxParallaxPx)
                        targetParallaxY = (targetParallaxY + vy * maxParallaxPx * dt * 2.4f)
                            .coerceIn(-maxParallaxPx, maxParallaxPx)
                        if (abs(vx) > 0.04f || abs(vy) > 0.04f) {
                            scheduleParallaxFrame()
                        }
                    }
                    lastSensorTimestampNs = event.timestamp
                } else if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    val nx = (-event.values[0] / 9.81f).coerceIn(-1f, 1f)
                    val ny = (event.values[1] / 9.81f - 0.5f).coerceIn(-1f, 1f)
                    targetParallaxX = nx * maxParallaxPx * 0.85f
                    targetParallaxY = ny * maxParallaxPx * 0.85f
                    scheduleParallaxFrame()
                }
            } catch (_: Exception) {
                // Ignore transient sensor glitches
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        private fun updateGyroRegistration() {
            val sm = sensorManager ?: return
            if (isEngineVisible && studioPrefs.gyroParallaxEnabled) {
                if (!sensorRegistered) {
                    val sensor = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
                        ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
                    if (sensor != null) {
                        lastSensorTimestampNs = 0L
                        sensorRegistered = runCatching {
                            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
                        }.getOrDefault(false)
                    }
                }
            } else {
                unregisterGyro()
            }
        }

        private fun unregisterGyro() {
            if (sensorRegistered) {
                runCatching { sensorManager?.unregisterListener(this) }
                sensorRegistered = false
            }
            lastSensorTimestampNs = 0L
            targetParallaxX = 0f
            targetParallaxY = 0f
            currentParallaxX = 0f
            currentParallaxY = 0f
        }

        private fun stopActiveAnimationsAndSensors() {
            mainHandler.removeCallbacks(parallaxFrameRunnable)
            parallaxLoopScheduled = false
            unlockAnimator?.cancel()
            unlockAnimator = null
            animProgress = 1f
            unregisterGyro()
        }

        private fun scheduleParallaxFrame() {
            if (!parallaxLoopScheduled && isEngineVisible) {
                parallaxLoopScheduled = true
                mainHandler.postDelayed(parallaxFrameRunnable, 28L)
            }
        }

        private fun triggerUnlockAnimation() {
            unlockAnimator?.cancel()
            val config = studioPrefs.getConfig()
            if (!config.unlockAnimEnabled) {
                animProgress = 1f
                drawFrame()
                return
            }

            val durationMs = (560f / config.unlockAnimSpeed).toLong().coerceIn(240L, 1200L)
            animProgress = 0f
            unlockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    animProgress = anim.animatedValue as Float
                    if (isEngineVisible) {
                        drawFrame()
                    }
                }
                start()
            }
        }

        private fun reloadBitmapsIfNeeded(force: Boolean) {
            val currentStamp = studioPrefs.depthUpdatedAt
            if (!force && currentStamp == loadedStamp && bgBitmap != null) return

            recycleBitmaps()
            loadedStamp = currentStamp

            val bgFile = studioPrefs.depthBgFile()
            if (bgFile.exists() && bgFile.length() > 0L) {
                bgBitmap = runCatching { BitmapFactory.decodeFile(bgFile.absolutePath) }.getOrNull()
            }

            val fgFile = studioPrefs.depthFgFile()
            if (studioPrefs.depthHasForeground && fgFile.exists() && fgFile.length() > 0L) {
                fgBitmap = runCatching { BitmapFactory.decodeFile(fgFile.absolutePath) }.getOrNull()
            }
        }

        private fun recycleBitmaps() {
            bgBitmap?.let { if (!it.isRecycled) it.recycle() }
            bgBitmap = null
            fgBitmap?.let { if (!it.isRecycled) it.recycle() }
            fgBitmap = null
        }

        private fun drawFrame() {
            val holder = surfaceHolder ?: return
            if (!holder.surface.isValid) return

            if (surfaceWidth <= 0 || surfaceHeight <= 0) {
                val rect = holder.surfaceFrame
                surfaceWidth = rect.width()
                surfaceHeight = rect.height()
            }
            if (surfaceWidth <= 0 || surfaceHeight <= 0) return

            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas() ?: return
                val w = canvas.width
                val h = canvas.height
                val config = studioPrefs.getConfig()
                val overscan = if (config.gyroParallaxEnabled) 1.07f else 1.0f

                // Layer 1 (Back): Background image or OLED gradient
                val bg = bgBitmap
                if (bg != null && !bg.isRecycled) {
                    drawLayerBitmap(
                        canvas, bg, w, h,
                        offsetX = currentParallaxX * 0.55f,
                        offsetY = currentParallaxY * 0.55f,
                        overscan = overscan
                    )
                } else {
                    drawFallbackBackdrop(canvas, w, h)
                }

                // Layer 2 (Middle): 7-style ClockRenderer with unlock animation & parallax
                val battery = runCatching {
                    batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 85
                }.getOrDefault(85)

                clockRenderer.draw(
                    canvas = canvas,
                    width = w,
                    height = h,
                    config = config,
                    animProgress = animProgress,
                    parallaxOffsetX = currentParallaxX,
                    parallaxOffsetY = currentParallaxY,
                    batteryPercent = battery
                )

                // Layer 3 (Front): Foreground subject cutout shifted strongest for 3D depth
                val fg = fgBitmap
                if (fg != null && !fg.isRecycled) {
                    drawLayerBitmap(
                        canvas, fg, w, h,
                        offsetX = currentParallaxX * 1.35f,
                        offsetY = currentParallaxY * 1.35f,
                        overscan = overscan
                    )
                }
            } catch (_: Exception) {
                // Safe guard against transient surface errors
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }

        private fun drawLayerBitmap(
            canvas: Canvas,
            bitmap: Bitmap,
            targetW: Int,
            targetH: Int,
            offsetX: Float,
            offsetY: Float,
            overscan: Float
        ) {
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            if (bw <= 0f || bh <= 0f) return
            val scale = max(targetW / bw, targetH / bh) * overscan
            val dx = (targetW - bw * scale) / 2f + offsetX
            val dy = (targetH - bh * scale) / 2f + offsetY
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
                intArrayOf(0x4438BDF8, 0x186366F1, 0x00000000),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallbackGlowPaint)
        }
    }
}
