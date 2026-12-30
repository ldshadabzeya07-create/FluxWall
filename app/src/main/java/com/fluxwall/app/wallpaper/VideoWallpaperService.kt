package com.fluxwall.app.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fluxwall.app.data.PrefsManager

/**
 * Dedicated Video Live Wallpaper service powered by Media3 ExoPlayer.
 * Plays ONLY the user's chosen private video (filesDir/active_video.mp4) with zero custom clock
 * overlay so Android's native system clock remains cleanly in front.
 */
@OptIn(UnstableApi::class)
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val prefsManager by lazy { PrefsManager(applicationContext) }

        private var exoPlayer: ExoPlayer? = null
        private var isEngineVisible = false
        private var hasValidSurface = false
        private var lastLoadedVideoStamp = -1L

        private val updateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                runOnMainThread {
                    when (intent?.action) {
                        PrefsManager.ACTION_VIDEO_UPDATED -> reloadMediaIfReady(forceReload = true)
                        PrefsManager.ACTION_VIDEO_AUDIO_CHANGED -> applyVolume()
                    }
                }
            }
        }

        private val playerListener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                releasePlayer()
                surfaceHolder?.let { drawEmptyBlackSurface(it) }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            prefsManager.prefs.registerOnSharedPreferenceChangeListener(this)
            val filter = IntentFilter().apply {
                addAction(PrefsManager.ACTION_VIDEO_UPDATED)
                addAction(PrefsManager.ACTION_VIDEO_AUDIO_CHANGED)
            }
            ContextCompat.registerReceiver(
                applicationContext,
                updateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            hasValidSurface = holder.surface != null && holder.surface.isValid
            runOnMainThread {
                reloadMediaIfReady(forceReload = true)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            hasValidSurface = holder.surface != null && holder.surface.isValid
            runOnMainThread {
                val player = exoPlayer
                if (player != null && hasValidSurface) {
                    player.setVideoSurface(holder.surface)
                    syncPlaybackState()
                } else {
                    reloadMediaIfReady(forceReload = false)
                }
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isEngineVisible = visible
            runOnMainThread {
                val currentStamp = prefsManager.videoUpdatedAt
                if ((visible || isPreview) && (exoPlayer == null || currentStamp != lastLoadedVideoStamp)) {
                    reloadMediaIfReady(forceReload = true)
                } else {
                    syncPlaybackState()
                }
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            hasValidSurface = false
            runOnMainThread {
                exoPlayer?.clearVideoSurface()
                releasePlayer()
            }
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            runCatching {
                prefsManager.prefs.unregisterOnSharedPreferenceChangeListener(this)
            }
            runCatching {
                applicationContext.unregisterReceiver(updateReceiver)
            }
            runOnMainThread {
                exoPlayer?.clearVideoSurface()
                releasePlayer()
            }
            mainHandler.removeCallbacksAndMessages(null)
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            runOnMainThread {
                when (key) {
                    PrefsManager.KEY_VIDEO_MUTED -> applyVolume()
                    PrefsManager.KEY_VIDEO_UPDATED_AT -> reloadMediaIfReady(forceReload = true)
                }
            }
        }

        private fun reloadMediaIfReady(forceReload: Boolean) {
            val holder = surfaceHolder ?: return
            val surface = holder.surface ?: return
            if (!surface.isValid) return

            val videoFile = prefsManager.activeVideoFile()
            if (!videoFile.exists() || videoFile.length() == 0L) {
                lastLoadedVideoStamp = -1L
                releasePlayer()
                drawEmptyBlackSurface(holder)
                return
            }

            val currentStamp = prefsManager.videoUpdatedAt
            if (!forceReload && exoPlayer != null && currentStamp == lastLoadedVideoStamp) {
                exoPlayer?.setVideoSurface(surface)
                syncPlaybackState()
                return
            }

            lastLoadedVideoStamp = currentStamp
            val player = exoPlayer ?: ExoPlayer.Builder(applicationContext).build().also { newPlayer ->
                newPlayer.addListener(playerListener)
                newPlayer.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                newPlayer.repeatMode = Player.REPEAT_MODE_ALL
                exoPlayer = newPlayer
            }

            player.volume = if (prefsManager.isVideoMuted) 0f else 1f
            player.setVideoSurface(surface)
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
            player.prepare()
            syncPlaybackState()
        }

        private fun syncPlaybackState() {
            val player = exoPlayer ?: return
            applyVolume(player)
            if (isEngineVisible || isPreview) {
                val surface = surfaceHolder?.surface
                if (surface != null && surface.isValid) {
                    player.setVideoSurface(surface)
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

        private fun applyVolume(target: ExoPlayer? = exoPlayer) {
            target?.volume = if (prefsManager.isVideoMuted) 0f else 1f
        }

        private fun releasePlayer() {
            val player = exoPlayer ?: return
            exoPlayer = null
            runCatching { player.removeListener(playerListener) }
            runCatching { player.clearVideoSurface() }
            runCatching { player.stop() }
            runCatching { player.release() }
        }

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
