package com.fluxwall.app.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import com.fluxwall.app.data.PrefsManager
import com.fluxwall.app.depth.DepthClockRenderer

/**
 * Dedicated 3D Depth Clock Live Wallpaper service.
 * Renders 3 layers onto the SurfaceHolder Canvas:
 *   1) Background photo (depth_bg.png)
 *   2) Giant tall frosted 3D clock + date
 *   3) Foreground cutout (depth_fg.png) over the clock
 * Ultra-low battery: redraws ONLY on visibility resume, ACTION_TIME_TICK (1/min), or settings change.
 */
class DepthClockWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = DepthEngine()

    inner class DepthEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val prefsManager by lazy { PrefsManager(applicationContext) }
        private val renderer = DepthClockRenderer()

        private var bgBitmap: Bitmap? = null
        private var fgBitmap: Bitmap? = null
        private var loadedStamp = -1L

        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var isEngineVisible = false
        private var needsRedraw = true

        private val timeAndUpdateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_TIME_TICK,
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED -> {
                        if (isEngineVisible) {
                            drawFrame()
                        } else {
                            needsRedraw = true
                        }
                    }
                    PrefsManager.ACTION_DEPTH_UPDATED -> {
                        reloadBitmapsIfNeeded(force = true)
                        if (isEngineVisible) {
                            drawFrame()
                        } else {
                            needsRedraw = true
                        }
                    }
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            prefsManager.prefs.registerOnSharedPreferenceChangeListener(this)

            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(PrefsManager.ACTION_DEPTH_UPDATED)
            }
            ContextCompat.registerReceiver(
                applicationContext,
                timeAndUpdateReceiver,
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
                // Always draw on resume so the clock minute & any settings changes are fresh
                drawFrame()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            surfaceWidth = 0
            surfaceHeight = 0
        }

        override fun onDestroy() {
            runCatching {
                prefsManager.prefs.unregisterOnSharedPreferenceChangeListener(this)
            }
            runCatching {
                applicationContext.unregisterReceiver(timeAndUpdateReceiver)
            }
            recycleBitmaps()
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            if (key == PrefsManager.KEY_DEPTH_UPDATED_AT) {
                reloadBitmapsIfNeeded(force = true)
            }
            if (isEngineVisible) {
                drawFrame()
            } else {
                needsRedraw = true
            }
        }

        private fun reloadBitmapsIfNeeded(force: Boolean) {
            val currentStamp = prefsManager.depthUpdatedAt
            if (!force && currentStamp == loadedStamp && bgBitmap != null) return

            recycleBitmaps()
            loadedStamp = currentStamp

            val bgFile = prefsManager.depthBgFile()
            if (bgFile.exists() && bgFile.length() > 0L) {
                bgBitmap = runCatching { BitmapFactory.decodeFile(bgFile.absolutePath) }.getOrNull()
            }

            val fgFile = prefsManager.depthFgFile()
            if (prefsManager.depthHasForeground && fgFile.exists() && fgFile.length() > 0L) {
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
                renderer.draw(
                    canvas = canvas,
                    width = canvas.width,
                    height = canvas.height,
                    bgBitmap = bgBitmap,
                    fgBitmap = fgBitmap,
                    config = prefsManager.getDepthConfig()
                )
                needsRedraw = false
            } catch (_: Exception) {
                // Ignore transient surface lock errors during rotation/teardown
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }
    }
}
