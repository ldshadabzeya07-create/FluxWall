package com.fluxwall.app

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.fluxwall.app.data.ClockColorPreset
import com.fluxwall.app.data.PrefsManager
import com.fluxwall.app.data.VideoImporter
import com.fluxwall.app.databinding.ActivityMainBinding
import com.fluxwall.app.depth.DepthImageProcessor
import com.fluxwall.app.wallpaper.DepthClockWallpaperService
import com.fluxwall.app.wallpaper.VideoWallpaperService
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager

    private var activeTab = Tab.VIDEO
    private var previewPlayer: MediaPlayer? = null
    private var previewSurface: Surface? = null
    private var isPreviewPrepared = false

    private val clockRefreshHandler = Handler(Looper.getMainLooper())
    private val clockRefreshRunnable = object : Runnable {
        override fun run() {
            if (activeTab == Tab.DEPTH) {
                binding.depthPreviewView.invalidate()
            }
            clockRefreshHandler.postDelayed(this, 15_000L)
        }
    }

    private enum class Tab { VIDEO, DEPTH }

    private val pickVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        binding.videoImportProgress.visibility = View.VISIBLE
        binding.videoEmptyHint.visibility = View.GONE
        lifecycleScope.launch {
            val result = VideoImporter.importVideo(this@MainActivity, uri)
            binding.videoImportProgress.visibility = View.GONE
            refreshVideoStatus()
            if (result.success) {
                startOrReloadVideoPreview()
            }
            Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
        }
    }

    private val pickPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        binding.depthProcessingOverlay.visibility = View.VISIBLE
        lifecycleScope.launch {
            val result = DepthImageProcessor.processPhoto(this@MainActivity, uri)
            binding.depthProcessingOverlay.visibility = View.GONE
            binding.depthPreviewView.reloadAssets()
            refreshDepthBadge()
            Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = PrefsManager(this)

        applyEdgeToEdgeInsets()
        applyRoundedPreviewClips()
        setupTabs()
        setupVideoTab()
        setupDepthTab()

        refreshVideoStatus()
        refreshMuteButton()
        refreshDepthControlsFromPrefs()
        refreshDepthBadge()
        binding.depthPreviewView.reloadAssets()
    }

    override fun onResume() {
        super.onResume()
        if (activeTab == Tab.VIDEO) {
            startOrReloadVideoPreview()
        } else {
            binding.depthPreviewView.invalidate()
        }
        clockRefreshHandler.postDelayed(clockRefreshRunnable, 15_000L)
    }

    override fun onPause() {
        clockRefreshHandler.removeCallbacks(clockRefreshRunnable)
        releaseVideoPreviewPlayer()
        super.onPause()
    }

    override fun onDestroy() {
        releaseVideoPreviewPlayer()
        previewSurface?.release()
        previewSurface = null
        super.onDestroy()
    }

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun applyRoundedPreviewClips() {
        val radiusPx = 20f * resources.displayMetrics.density
        val outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        binding.videoPreviewFrame.outlineProvider = outlineProvider
        binding.videoPreviewFrame.clipToOutline = true
        binding.depthPreviewFrame.outlineProvider = outlineProvider
        binding.depthPreviewFrame.clipToOutline = true
    }

    private fun setupTabs() {
        binding.tabVideo.setOnClickListener { switchTab(Tab.VIDEO) }
        binding.tabDepth.setOnClickListener { switchTab(Tab.DEPTH) }
    }

    private fun switchTab(target: Tab) {
        if (activeTab == target) return
        activeTab = target

        val isVideo = target == Tab.VIDEO
        binding.videoTabScroll.visibility = if (isVideo) View.VISIBLE else View.GONE
        binding.depthTabScroll.visibility = if (isVideo) View.GONE else View.VISIBLE

        if (isVideo) {
            binding.tabVideo.setBackgroundResource(R.drawable.bg_tab_selected)
            binding.tabVideo.setTextColor(getColor(R.color.text_primary))
            binding.tabDepth.background = null
            binding.tabDepth.setTextColor(getColor(R.color.text_secondary))
            startOrReloadVideoPreview()
        } else {
            releaseVideoPreviewPlayer()
            binding.tabDepth.setBackgroundResource(R.drawable.bg_tab_selected)
            binding.tabDepth.setTextColor(getColor(R.color.text_primary))
            binding.tabVideo.background = null
            binding.tabVideo.setTextColor(getColor(R.color.text_secondary))
            binding.depthPreviewView.reloadAssets()
        }
    }

    private fun setupVideoTab() {
        binding.videoTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                previewSurface?.release()
                previewSurface = Surface(surface)
                if (activeTab == Tab.VIDEO) {
                    startOrReloadVideoPreview()
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                previewPlayer?.let { mp ->
                    if (isPreviewPrepared) {
                        applyTextureCenterCrop(mp.videoWidth, mp.videoHeight)
                    }
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                releaseVideoPreviewPlayer()
                previewSurface?.release()
                previewSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }

        binding.btnPickVideo.setOnClickListener {
            pickVideoLauncher.launch(arrayOf("video/mp4"))
        }

        binding.btnToggleMute.setOnClickListener {
            prefs.isVideoMuted = !prefs.isVideoMuted
            refreshMuteButton()
            val vol = if (prefs.isVideoMuted) 0f else 1f
            if (isPreviewPrepared) {
                runCatching { previewPlayer?.setVolume(vol, vol) }
            }
            sendBroadcast(Intent(PrefsManager.ACTION_VIDEO_AUDIO_CHANGED).setPackage(packageName))
        }

        binding.btnSetVideoWallpaper.setOnClickListener {
            val file = prefs.activeVideoFile()
            if (!file.exists() || file.length() == 0L) {
                Toast.makeText(this, "Pick an MP4 video first.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            launchLiveWallpaperPicker(VideoWallpaperService::class.java)
        }
    }

    private fun setupDepthTab() {
        binding.btnPickPhoto.setOnClickListener {
            pickPhotoLauncher.launch(arrayOf("image/*"))
        }

        binding.btnFormatToggle.setOnClickListener {
            prefs.is24Hour = !prefs.is24Hour
            refreshDepthControlsFromPrefs()
            binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
        }

        binding.sliderClockSize.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockScale = value
            binding.labelSizeValue.text = "${(value * 100f).roundToInt()}%"
            binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
        }

        binding.sliderVerticalPos.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockVerticalPos = value
            binding.labelVerticalValue.text = "${(value * 100f).roundToInt()}%"
            binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
        }

        binding.sliderOpacity.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockOpacity = value
            binding.labelOpacityValue.text = "${(value * 100f).roundToInt()}%"
            binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
        }

        binding.swatchWhite.setOnClickListener { selectPreset(ClockColorPreset.FROSTED_WHITE) }
        binding.swatchCyan.setOnClickListener { selectPreset(ClockColorPreset.ICE_CYAN) }
        binding.swatchGold.setOnClickListener { selectPreset(ClockColorPreset.SOFT_GOLD) }
        binding.swatchPink.setOnClickListener { selectPreset(ClockColorPreset.WARM_PINK) }

        binding.btnSetDepthWallpaper.setOnClickListener {
            val bgFile = prefs.depthBgFile()
            if (!bgFile.exists() || bgFile.length() == 0L) {
                Toast.makeText(this, "Pick a photo first to build your 3D Depth wallpaper.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            launchLiveWallpaperPicker(DepthClockWallpaperService::class.java)
        }
    }

    private fun selectPreset(preset: ClockColorPreset) {
        prefs.clockColorPreset = preset
        refreshDepthControlsFromPrefs()
        binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
    }

    private fun refreshDepthControlsFromPrefs() {
        binding.sliderClockSize.value = prefs.clockScale
        binding.labelSizeValue.text = "${(prefs.clockScale * 100f).roundToInt()}%"

        binding.sliderVerticalPos.value = prefs.clockVerticalPos
        binding.labelVerticalValue.text = "${(prefs.clockVerticalPos * 100f).roundToInt()}%"

        binding.sliderOpacity.value = prefs.clockOpacity
        binding.labelOpacityValue.text = "${(prefs.clockOpacity * 100f).roundToInt()}%"

        binding.btnFormatToggle.text = if (prefs.is24Hour) "Format: 24h" else "Format: 12h"

        val selected = prefs.clockColorPreset
        binding.labelPresetName.text = selected.label
        val swatches = listOf(
            binding.swatchWhite to ClockColorPreset.FROSTED_WHITE,
            binding.swatchCyan to ClockColorPreset.ICE_CYAN,
            binding.swatchGold to ClockColorPreset.SOFT_GOLD,
            binding.swatchPink to ClockColorPreset.WARM_PINK
        )
        swatches.forEach { (view, preset) ->
            val scale = if (preset == selected) 1.22f else 0.92f
            view.scaleX = scale
            view.scaleY = scale
            view.alpha = if (preset == selected) 1.0f else 0.65f
        }
    }

    private fun refreshDepthBadge() {
        val bgExists = prefs.depthBgFile().exists()
        binding.depthSubjectBadge.text = when {
            !bgExists -> "Pick a photo for 3D depth"
            prefs.depthHasForeground -> "3D Subject Cutout Active"
            else -> "Photo Ready (Standard Layer)"
        }
    }

    private fun refreshVideoStatus() {
        val file = prefs.activeVideoFile()
        if (file.exists() && file.length() > 0L) {
            binding.videoEmptyHint.visibility = View.GONE
            binding.videoStatusText.text = "Active private MP4 ready (${VideoImporter.formatMb(file.length())})"
        } else {
            binding.videoEmptyHint.visibility = View.VISIBLE
            binding.videoStatusText.text = "No active MP4 video selected"
        }
    }

    private fun refreshMuteButton() {
        binding.btnToggleMute.text = getString(
            if (prefs.isVideoMuted) R.string.sound_muted else R.string.sound_unmuted
        )
    }

    private fun startOrReloadVideoPreview() {
        val surface = previewSurface ?: return
        val file = prefs.activeVideoFile()
        if (!file.exists() || file.length() == 0L) {
            releaseVideoPreviewPlayer()
            refreshVideoStatus()
            return
        }

        releaseVideoPreviewPlayer()
        isPreviewPrepared = false
        val mp = MediaPlayer()
        try {
            mp.setDataSource(file.absolutePath)
            mp.setSurface(surface)
            mp.isLooping = true
            mp.setOnVideoSizeChangedListener { _, w, h ->
                applyTextureCenterCrop(w, h)
            }
            mp.setOnPreparedListener { player ->
                isPreviewPrepared = true
                val vol = if (prefs.isVideoMuted) 0f else 1f
                player.setVolume(vol, vol)
                applyTextureCenterCrop(player.videoWidth, player.videoHeight)
                player.start()
            }
            mp.setOnErrorListener { _, _, _ ->
                releaseVideoPreviewPlayer()
                true
            }
            previewPlayer = mp
            mp.prepareAsync()
        } catch (_: Exception) {
            runCatching { mp.release() }
            previewPlayer = null
        }
    }

    private fun applyTextureCenterCrop(videoW: Int, videoH: Int) {
        val viewW = binding.videoTextureView.width.toFloat()
        val viewH = binding.videoTextureView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return

        val scaleX = videoW / viewW
        val scaleY = videoH / viewH
        val maxScale = max(scaleX, scaleY)
        val normScaleX = scaleX / maxScale
        val normScaleY = scaleY / maxScale

        // Stretch to fill viewport without distortion (center-crop)
        val sx = 1f / normScaleX
        val sy = 1f / normScaleY
        val matrix = Matrix().apply {
            setScale(sx, sy, viewW / 2f, viewH / 2f)
        }
        binding.videoTextureView.setTransform(matrix)
    }

    private fun releaseVideoPreviewPlayer() {
        isPreviewPrepared = false
        val mp = previewPlayer ?: return
        previewPlayer = null
        runCatching {
            if (mp.isPlaying) mp.stop()
        }
        runCatching { mp.reset() }
        runCatching { mp.release() }
    }

    private fun launchLiveWallpaperPicker(serviceClass: Class<*>) {
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, serviceClass)
            )
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            runCatching {
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            }.onFailure {
                Toast.makeText(
                    this,
                    "Live Wallpaper picker is unavailable on this device.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
