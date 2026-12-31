package com.fluxwall.app.wallpaper

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import android.view.animation.DecelerateInterpolator
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fluxwall.app.data.StudioPrefs

/**
 * Video + Clock Live Wallpaper service powered by Media3 ExoPlayer.
 * - When Clock Overlay is OFF: attaches ExoPlayer directly to holder.surface (zero overhead).
 * - When Clock Overlay is ON: composites ExoPlayer video beneath ClockRenderer via GlVideoClockRenderer,
 *   with automatic safe fallback to direct ExoPlayer if GL initialization fails.
 */
@OptIn(UnstableApi::class)
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val studioPrefs by lazy { StudioPrefs(applicationContext) }
        private val batteryManager by lazy {
            applicationContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        }

        private var exoPlayer: ExoPlayer? = null
        private var glRenderer: GlVideoClockRenderer? = null
        private var glFallbackActive = false

        private var isEngineVisible = false
        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var lastLoadedVideoStamp = -1L

        private var animProgress = 1f
        private var unlockAnimator: ValueAnimator? = null

        private val eventReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                runOnMainThread {
                    when (intent?.action) {
                        StudioPrefs.ACTION_VIDEO_UPDATED -> setupOrReloadPipeline(forceReload = true)
                        StudioPrefs.ACTION_VIDEO_AUDIO_CHANGED -> applyVolume()
                        Intent.ACTION_TIME_TICK,
                        Intent.ACTION_TIME_CHANGED,
                        Intent.ACTION_TIMEZONE_CHANGED -> refreshGlOverlay()
                        Intent.ACTION_USER_PRESENT,
                        Intent.ACTION_SCREEN_ON -> {
                            if (isEngineVisible && studioPrefs.videoClockOverlayEnabled) {
                                triggerUnlockAnimation()
                            }
                        }
                    }
                }
            }
        }

        private val playerListener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    glRenderer?.updateVideoSize(videoSize.width, videoSize.height)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                releaseAll()
                surfaceHolder?.let { drawEmptyBlackSurface(it) }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            studioPrefs.prefs.registerOnSharedPreferenceChangeListener(this)
            val filter = IntentFilter().apply {
                addAction(StudioPrefs.ACTION_VIDEO_UPDATED)
                addAction(StudioPrefs.ACTION_VIDEO_AUDIO_CHANGED)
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
            runOnMainThread {
                setupOrReloadPipeline(forceReload = true)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceWidth = width
            surfaceHeight = height
            runOnMainThread {
                val gl = glRenderer
                if (gl != null) {
                    gl.updateSize(width, height)
                } else {
                    val player = exoPlayer
                    if (player != null && holder.surface.isValid) {
                        player.setVideoSurface(holder.surface)
                        syncPlaybackState()
                    } else {
                        setupOrReloadPipeline(forceReload = false)
                    }
                }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isEngineVisible = visible
            runOnMainThread {
                val currentStamp = studioPrefs.videoUpdatedAt
                if ((visible || isPreview) && (exoPlayer == null || currentStamp != lastLoadedVideoStamp)) {
                    setupOrReloadPipeline(forceReload = true)
                } else {
                    syncPlaybackState()
                }
                if (visible && studioPrefs.videoClockOverlayEnabled) {
                    triggerUnlockAnimation()
                } else if (!visible) {
                    unlockAnimator?.cancel()
                    unlockAnimator = null
                    animProgress = 1f
                }
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            runOnMainThread {
                releaseAll()
            }
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            runCatching { studioPrefs.prefs.unregisterOnSharedPreferenceChangeListener(this) }
            runCatching { applicationContext.unregisterReceiver(eventReceiver) }
            runOnMainThread {
                releaseAll()
            }
            mainHandler.removeCallbacksAndMessages(null)
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            runOnMainThread {
                when (key) {
                    StudioPrefs.KEY_VIDEO_MUTED -> applyVolume()
                    StudioPrefs.KEY_VIDEO_UPDATED_AT -> setupOrReloadPipeline(forceReload = true)
                    StudioPrefs.KEY_VIDEO_CLOCK_OVERLAY -> {
                        glFallbackActive = false
                        setupOrReloadPipeline(forceReload = true)
                    }
                    else -> refreshGlOverlay()
                }
            }
        }

        private fun setupOrReloadPipeline(forceReload: Boolean) {
            val holder = surfaceHolder ?: return
            val surface = holder.surface ?: return
            if (!surface.isValid) return

            val videoFile = studioPrefs.activeVideoFile()
            if (!videoFile.exists() || videoFile.length() == 0L) {
                lastLoadedVideoStamp = -1L
                releaseAll()
                drawEmptyBlackSurface(holder)
                return
            }

            val useGlOverlay = studioPrefs.videoClockOverlayEnabled && !glFallbackActive
            val currentStamp = studioPrefs.videoUpdatedAt

            if (!forceReload && exoPlayer != null && currentStamp == lastLoadedVideoStamp) {
                if (!useGlOverlay) {
                    exoPlayer?.setVideoSurface(surface)
                }
                syncPlaybackState()
                return
            }

            releaseAll()
            lastLoadedVideoStamp = currentStamp

            val player = ExoPlayer.Builder(applicationContext).build().also { newPlayer ->
                newPlayer.addListener(playerListener)
                newPlayer.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                newPlayer.repeatMode = Player.REPEAT_MODE_ALL
                newPlayer.volume = if (studioPrefs.isVideoMuted) 0f else 1f
                exoPlayer = newPlayer
            }

            if (useGlOverlay) {
                val w = surfaceWidth.takeIf { it > 0 } ?: holder.surfaceFrame.width().coerceAtLeast(720)
                val h = surfaceHeight.takeIf { it > 0 } ?: holder.surfaceFrame.height().coerceAtLeast(1280)
                val renderer = GlVideoClockRenderer(
                    windowSurface = surface,
                    initialWidth = w,
                    initialHeight = h,
                    onVideoSurfaceReady = { glVideoSurface ->
                        runOnMainThread {
                            val currentPlayer = exoPlayer ?: return@runOnMainThread
                            currentPlayer.setVideoSurface(glVideoSurface)
                            currentPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                            currentPlayer.prepare()
                            syncPlaybackState()
                        }
                    },
                    onFatalGlError = {
                        runOnMainThread {
                            glFallbackActive = true
                            glRenderer?.release()
                            glRenderer = null
                            val fallbackSurface = surfaceHolder?.surface
                            val currentPlayer = exoPlayer
                            if (currentPlayer != null && fallbackSurface != null && fallbackSurface.isValid) {
                                currentPlayer.setVideoSurface(fallbackSurface)
                                currentPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                                currentPlayer.prepare()
                                syncPlaybackState()
                            }
                        }
                    }
                )
                glRenderer = renderer
                renderer.start(studioPrefs.getConfig(), readBatteryPercent())
            } else {
                player.setVideoSurface(surface)
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                player.prepare()
                syncPlaybackState()
            }
        }

        private fun syncPlaybackState() {
            val player = exoPlayer ?: return
            applyVolume(player)
            if (isEngineVisible || isPreview) {
                if (glRenderer == null) {
                    val surface = surfaceHolder?.surface
                    if (surface != null && surface.isValid) {
                        player.setVideoSurface(surface)
                    }
                }
                player.playWhenReady = true
                if (!player.isPlaying) {
                    player.play()
                }
            } else {
                player.playWhenReady = false
                if (player.isPlaying) {
                    player.pause()
                }
            }
        }

        private fun refreshGlOverlay() {
            glRenderer?.updateOverlay(studioPrefs.getConfig(), animProgress, readBatteryPercent())
        }

        private fun triggerUnlockAnimation() {
            unlockAnimator?.cancel()
            val config = studioPrefs.getConfig()
            if (!config.unlockAnimEnabled) {
                animProgress = 1f
                refreshGlOverlay()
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
                        refreshGlOverlay()
                    }
                }
                start()
            }
        }

        private fun applyVolume(target: ExoPlayer? = exoPlayer) {
            target?.volume = if (studioPrefs.isVideoMuted) 0f else 1f
        }

        private fun releaseAll() {
            unlockAnimator?.cancel()
            unlockAnimator = null
            animProgress = 1f

            val player = exoPlayer
            exoPlayer = null
            if (player != null) {
                runCatching { player.removeListener(playerListener) }
                runCatching { player.clearVideoSurface() }
                runCatching { player.stop() }
                runCatching { player.release() }
            }

            glRenderer?.release()
            glRenderer = null
        }

        private fun readBatteryPercent(): Int = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.coerceIn(0, 100) ?: 85
        }.getOrDefault(85)

        private fun drawEmptyBlackSurface(holder: SurfaceHolder) {
            if (!holder.surface.isValid) return
            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas() ?: return
                canvas.drawColor(Color.BLACK)
            } catch (_: Exception) {
                // Ignore if surface is already detached
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }

        private fun runOnMainThread(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                block()
            } else {
                mainHandler.post(block)
            }
        }
    }
}
