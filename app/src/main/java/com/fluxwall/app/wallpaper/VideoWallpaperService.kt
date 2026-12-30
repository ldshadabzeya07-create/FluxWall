package com.fluxwall.app.wallpaper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import com.fluxwall.app.data.PrefsManager

/**
 * Dedicated Video Live Wallpaper service.
 * Plays ONLY the user's chosen private video (filesDir/active_video.mp4) with zero custom clock
 * overlay so Android's native system clock remains cleanly in front.
 */
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private val prefsManager by lazy { PrefsManager(applicationContext) }
        private var mediaPlayer: MediaPlayer? = null
        private var isPrepared = false
        private var isEngineVisible = false
        private var lastLoadedVideoStamp = -1L

        private val updateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    PrefsManager.ACTION_VIDEO_UPDATED -> {
                        initMediaPlayer()
                    }
                    PrefsManager.ACTION_VIDEO_AUDIO_CHANGED -> {
                        applyVolume()
                    }
                }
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
            initMediaPlayer()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            if (mediaPlayer == null) {
                drawPlaceholder(holder)
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isEngineVisible = visible
            if (visible) {
                val currentStamp = prefsManager.videoUpdatedAt
                if (mediaPlayer == null || currentStamp != lastLoadedVideoStamp) {
                    initMediaPlayer()
                } else if (isPrepared) {
                    applyVolume()
                    runCatching {
                        if (mediaPlayer?.isPlaying == false) {
                            mediaPlayer?.start()
                        }
                    }
                }
            } else {
                if (isPrepared) {
                    runCatching {
                        if (mediaPlayer?.isPlaying == true) {
                            mediaPlayer?.pause()
                        }
                    }
                }
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            releaseMediaPlayer()
        }

        override fun onDestroy() {
            runCatching {
                prefsManager.prefs.unregisterOnSharedPreferenceChangeListener(this)
            }
            runCatching {
                applicationContext.unregisterReceiver(updateReceiver)
            }
            releaseMediaPlayer()
            super.onDestroy()
        }

        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            when (key) {
                PrefsManager.KEY_VIDEO_MUTED -> applyVolume()
                PrefsManager.KEY_VIDEO_UPDATED_AT -> initMediaPlayer()
            }
        }

        private fun initMediaPlayer() {
            val holder = surfaceHolder ?: return
            if (!holder.surface.isValid) return

            releaseMediaPlayer()

            val videoFile = prefsManager.activeVideoFile()
            if (!videoFile.exists() || videoFile.length() == 0L) {
                lastLoadedVideoStamp = -1L
                drawPlaceholder(holder)
                return
            }

            lastLoadedVideoStamp = prefsManager.videoUpdatedAt
            isPrepared = false

            val player = MediaPlayer()
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                player.setDataSource(videoFile.absolutePath)
                player.setDisplay(holder)
                player.isLooping = true
                player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                player.setOnPreparedListener { mp ->
                    isPrepared = true
                    applyVolume(mp)
                    if (isEngineVisible) {
                        runCatching { mp.start() }
                    }
                }
                player.setOnErrorListener { _, _, _ ->
                    releaseMediaPlayer()
                    drawPlaceholder(holder)
                    true
                }
                mediaPlayer = player
                player.prepareAsync()
            } catch (_: Exception) {
                runCatching { player.release() }
                mediaPlayer = null
                isPrepared = false
                drawPlaceholder(holder)
            }
        }

        private fun applyVolume(target: MediaPlayer? = mediaPlayer) {
            if (!isPrepared && target == mediaPlayer) return
            val vol = if (prefsManager.isVideoMuted) 0f else 1f
            runCatching {
                target?.setVolume(vol, vol)
            }
        }

        private fun releaseMediaPlayer() {
            isPrepared = false
            val player = mediaPlayer ?: return
            mediaPlayer = null
            runCatching {
                if (player.isPlaying) {
                    player.stop()
                }
            }
            runCatching { player.reset() }
            runCatching { player.release() }
        }

        private fun drawPlaceholder(holder: SurfaceHolder) {
            if (!holder.surface.isValid) return
            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas() ?: return
                canvas.drawColor(Color.BLACK)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x99CBD5E1.toInt()
                    textAlign = Paint.Align.CENTER
                    textSize = (canvas.width * 0.042f).coerceAtLeast(32f)
                }
                canvas.drawText(
                    "Open FluxWall to pick an MP4 video",
                    canvas.width / 2f,
                    canvas.height / 2f,
                    paint
                )
            } catch (_: Exception) {
                // Ignore if surface is already detached
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }
    }
}
