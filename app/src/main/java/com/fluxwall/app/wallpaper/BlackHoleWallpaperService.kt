package com.fluxwall.app.wallpaper

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Canvas
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.fluxwall.app.data.StudioPrefs
import com.fluxwall.app.render.BlackHoleScene
import com.fluxwall.app.render.ClockRenderer

/**
 * Built-in pitch-black AMOLED live wallpaper featuring a smoothly rotating white
 * Interstellar-style Black Hole accretion ring + ClockRenderer (defaulting to ORBITAL_DIAL)
 * + live Date & Battery %. Pauses completely when invisible for ultra-low battery usage.
 */
class BlackHoleWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = BlackHoleEngine()

    inner class BlackHoleEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val studioPrefs by lazy { StudioPrefs(applicationContext) }
        private val batteryManager by lazy {
            applicationContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        }
        private val blackHoleScene = BlackHoleScene()
        private val clockRenderer = ClockRenderer()

        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var isEngineVisible = false

        private var phaseDeg = 0f
        private var animProgress = 1f
        private var unlockAnimator: ValueAnimator? = null
        private var loopRunning = false

        private val frameRunnable = object : Runnable {
            override fun run() {
                if (!isEngineVisible && !isPreview) {
                    loopRunning = false
                    return
                }
                phaseDeg = (phaseDeg + 0.55f) % 360f
                drawFrame()
                mainHandler.postDelayed(this, 30L)
            }
        }

        private val eventReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                runCatching {
                    when (intent?.action) {
                        Intent.ACTION_USER_PRESENT,
                        Intent.ACTION_SCREEN_ON -> {
                            if (isEngineVisible) triggerUnlockAnimation()
                        }
                        Intent.ACTION_TIME_TICK,
                        Intent.ACTION_TIME_CHANGED,
                        Intent.ACTION_TIMEZONE_CHANGED -> {
                            if (isEngineVisible) drawFrame()
                        }
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            studioPrefs.prefs.registerOnSharedPreferenceChangeListener(this)
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(
                applicationContext,
                eventReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            val rect = holder.surfaceFrame
            surfaceWidth = rect.width()
            surfaceHeight = rect.height()
            drawFrame()
            if (isEngineVisible || isPreview) {
                startLoop()
            }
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
            if (visible || isPreview) {
                triggerUnlockAnimation()
                startLoop()
            } else {
                stopLoop()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            stopLoop()
            surfaceWidth = 0
            surfaceHeight = 0
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            stopLoop()
            runCatching { studioPrefs.prefs.unregisterOnSharedPreferenceChangeListener(this) }
            runCatching { applicationContext.unregisterReceiver(eventReceiver) }
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            if (isEngineVisible || isPreview) {
                drawFrame()
            }
        }

        private fun startLoop() {
            if (!loopRunning) {
                loopRunning = true
                mainHandler.post(frameRunnable)
            }
        }

        private fun stopLoop() {
            loopRunning = false
            mainHandler.removeCallbacks(frameRunnable)
            unlockAnimator?.cancel()
            unlockAnimator = null
            animProgress = 1f
        }

        private fun triggerUnlockAnimation() {
            unlockAnimator?.cancel()
            val config = studioPrefs.getConfig()
            if (!config.unlockAnimEnabled) {
                animProgress = 1f
                return
            }
            val durationMs = (560f / config.unlockAnimSpeed).toLong().coerceIn(240L, 1200L)
            animProgress = 0f
            unlockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    animProgress = anim.animatedValue as Float
                }
                start()
            }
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
                val bhCenterX = w * (0.14f + 0.72f * config.posX)
                val bhCenterY = h * (0.12f + 0.72f * config.posY)

                blackHoleScene.draw(canvas, w, h, bhCenterX, bhCenterY, phaseDeg)

                val battery = runCatching {
                    batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 85
                }.getOrDefault(85)

                clockRenderer.draw(
                    canvas = canvas,
                    width = w,
                    height = h,
                    config = config,
                    overrideStyle = config.blackHoleStyle,
                    animProgress = animProgress,
                    orbitalPhaseDeg = phaseDeg,
                    batteryPercent = battery
                )
            } catch (_: Exception) {
                // Safe guard against transient surface errors
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }
    }
}
