package com.fluxwall.app

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.fluxwall.app.data.ClockColorPreset
import com.fluxwall.app.data.PrefsManager
import com.fluxwall.app.data.VideoImporter
import com.fluxwall.app.databinding.ActivityMainBinding
import com.fluxwall.app.databinding.DialogSettingsSheetBinding
import com.fluxwall.app.depth.DepthImageProcessor
import com.fluxwall.app.wallpaper.DepthClockWallpaperService
import com.fluxwall.app.wallpaper.VideoWallpaperService
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager

    private var activeTab = Tab.VIDEO
    private var previewPlayer: ExoPlayer? = null
    private var isTextureAvailable = false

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
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        binding.previewProgress.visibility = View.VISIBLE
        binding.videoEmptyIcon.visibility = View.GONE
        lifecycleScope.launch {
            val result = VideoImporter.importVideo(this@MainActivity, uri)
            binding.previewProgress.visibility = View.GONE
            if (result.success) {
                startOrReloadVideoPreview()
            } else {
                refreshVideoEmptyState()
                Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        binding.previewProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val result = DepthImageProcessor.processPhoto(this@MainActivity, uri)
            binding.previewProgress.visibility = View.GONE
            binding.depthPreviewView.reloadAssets()
            if (!result.success) {
                Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val previewPlayerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            applyTextureCenterCrop(videoSize.width, videoSize.height)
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
        applyRoundedPreviewClip()
        setupTopBarAndTabs()
        setupPreviewSurface()
        setupBottomActions()

        refreshVideoEmptyState()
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
        super.onDestroy()
    }

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun applyRoundedPreviewClip() {
        val radiusPx = 22f * resources.displayMetrics.density
        binding.previewCard.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        binding.previewCard.clipToOutline = true
    }

    private fun setupTopBarAndTabs() {
        binding.headerTitle.text = getString(R.string.app_name)
        binding.tabVideo.setOnClickListener { switchTab(Tab.VIDEO) }
        binding.tabDepth.setOnClickListener { switchTab(Tab.DEPTH) }
        binding.btnSettings.setOnClickListener { showSettingsSheet() }
    }

    private fun setupPreviewSurface() {
        binding.videoTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                isTextureAvailable = true
                if (activeTab == Tab.VIDEO) {
                    startOrReloadVideoPreview()
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                previewPlayer?.videoSize?.let { size ->
                    if (size.width > 0 && size.height > 0) {
                        applyTextureCenterCrop(size.width, size.height)
                    }
                }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                isTextureAvailable = false
                releaseVideoPreviewPlayer()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }

        binding.previewCard.setOnClickListener {
            if (activeTab == Tab.VIDEO) {
                openGalleryForCurrentTab()
            }
        }
        binding.depthPreviewView.onVerticalDragListener = { newPos ->
            prefs.clockVerticalPos = newPos
        }
        binding.depthPreviewView.onTapListener = {
            openGalleryForCurrentTab()
        }
    }

    private fun setupBottomActions() {
        binding.btnChooseMedia.setOnClickListener { openGalleryForCurrentTab() }
        binding.btnSetWallpaper.setOnClickListener {
            if (activeTab == Tab.VIDEO) {
                val file = prefs.activeVideoFile()
                if (!file.exists() || file.length() == 0L) {
                    openGalleryForCurrentTab()
                    return@setOnClickListener
                }
                launchLiveWallpaperPicker(VideoWallpaperService::class.java)
            } else {
                val bgFile = prefs.depthBgFile()
                if (!bgFile.exists() || bgFile.length() == 0L) {
                    openGalleryForCurrentTab()
                    return@setOnClickListener
                }
                launchLiveWallpaperPicker(DepthClockWallpaperService::class.java)
            }
        }
    }

    private fun openGalleryForCurrentTab() {
        if (activeTab == Tab.VIDEO) {
            pickVideoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        } else {
            pickPhotoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    private fun switchTab(target: Tab) {
        if (activeTab == target) return
        activeTab = target

        val isVideo = target == Tab.VIDEO
        binding.videoTextureView.visibility = if (isVideo) View.VISIBLE else View.GONE
        binding.depthPreviewView.visibility = if (isVideo) View.GONE else View.VISIBLE

        if (isVideo) {
            binding.tabVideo.setBackgroundResource(R.drawable.bg_tab_selected)
            binding.tabVideo.setTextColor(getColor(R.color.text_primary))
            binding.tabDepth.background = null
            binding.tabDepth.setTextColor(getColor(R.color.text_secondary))
            binding.btnChooseMedia.setText(R.string.choose_video)
            refreshVideoEmptyState()
            startOrReloadVideoPreview()
        } else {
            releaseVideoPreviewPlayer()
            binding.videoEmptyIcon.visibility = View.GONE
            binding.tabDepth.setBackgroundResource(R.drawable.bg_tab_selected)
            binding.tabDepth.setTextColor(getColor(R.color.text_primary))
            binding.tabVideo.background = null
            binding.tabVideo.setTextColor(getColor(R.color.text_secondary))
            binding.btnChooseMedia.setText(R.string.choose_photo)
            binding.depthPreviewView.reloadAssets()
        }
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val sheetBinding = DialogSettingsSheetBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.window?.setDimAmount(0.25f)
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)

        val isVideo = activeTab == Tab.VIDEO
        sheetBinding.sheetTitle.setText(
            if (isVideo) R.string.settings_video_title else R.string.settings_depth_title
        )
        sheetBinding.videoSettingsGroup.visibility = if (isVideo) View.VISIBLE else View.GONE
        sheetBinding.depthSettingsGroup.visibility = if (isVideo) View.GONE else View.VISIBLE

        if (isVideo) {
            sheetBinding.switchMuteSound.isChecked = prefs.isVideoMuted
            sheetBinding.switchMuteSound.setOnCheckedChangeListener { _, isChecked ->
                prefs.isVideoMuted = isChecked
                previewPlayer?.volume = if (isChecked) 0f else 1f
                sendBroadcast(Intent(PrefsManager.ACTION_VIDEO_AUDIO_CHANGED).setPackage(packageName))
            }
        } else {
            syncDepthSheetUi(sheetBinding)

            sheetBinding.switch24Hour.setOnCheckedChangeListener { _, isChecked ->
                prefs.is24Hour = isChecked
                binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
            }

            sheetBinding.sliderClockSize.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                prefs.clockScale = value
                sheetBinding.labelSizeValue.text = "${(value * 100f).roundToInt()}%"
                binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
            }

            sheetBinding.sliderVerticalPos.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                prefs.clockVerticalPos = value
                sheetBinding.labelVerticalValue.text = "${(value * 100f).roundToInt()}%"
                binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
            }

            sheetBinding.sliderOpacity.addOnChangeListener { _, value, fromUser ->
                if (!fromUser) return@addOnChangeListener
                prefs.clockOpacity = value
                sheetBinding.labelOpacityValue.text = "${(value * 100f).roundToInt()}%"
                binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
            }

            val selectPreset: (ClockColorPreset) -> Unit = { preset ->
                prefs.clockColorPreset = preset
                syncDepthSheetUi(sheetBinding)
                binding.depthPreviewView.updateConfig(prefs.getDepthConfig())
            }
            sheetBinding.swatchWhite.setOnClickListener { selectPreset(ClockColorPreset.FROSTED_WHITE) }
            sheetBinding.swatchCyan.setOnClickListener { selectPreset(ClockColorPreset.ICE_CYAN) }
            sheetBinding.swatchGold.setOnClickListener { selectPreset(ClockColorPreset.SOFT_GOLD) }
            sheetBinding.swatchPink.setOnClickListener { selectPreset(ClockColorPreset.WARM_PINK) }
        }

        dialog.show()
    }

    private fun syncDepthSheetUi(sheetBinding: DialogSettingsSheetBinding) {
        sheetBinding.switch24Hour.isChecked = prefs.is24Hour
        sheetBinding.sliderClockSize.value = prefs.clockScale
        sheetBinding.labelSizeValue.text = "${(prefs.clockScale * 100f).roundToInt()}%"
        sheetBinding.sliderVerticalPos.value = prefs.clockVerticalPos
        sheetBinding.labelVerticalValue.text = "${(prefs.clockVerticalPos * 100f).roundToInt()}%"
        sheetBinding.sliderOpacity.value = prefs.clockOpacity
        sheetBinding.labelOpacityValue.text = "${(prefs.clockOpacity * 100f).roundToInt()}%"

        val selected = prefs.clockColorPreset
        sheetBinding.labelPresetName.text = selected.label
        val swatches = listOf(
            sheetBinding.swatchWhite to ClockColorPreset.FROSTED_WHITE,
            sheetBinding.swatchCyan to ClockColorPreset.ICE_CYAN,
            sheetBinding.swatchGold to ClockColorPreset.SOFT_GOLD,
            sheetBinding.swatchPink to ClockColorPreset.WARM_PINK
        )
        swatches.forEach { (view, preset) ->
            val scale = if (preset == selected) 1.2f else 0.92f
            view.scaleX = scale
            view.scaleY = scale
            view.alpha = if (preset == selected) 1.0f else 0.6f
        }
    }

    private fun refreshVideoEmptyState() {
        val file = prefs.activeVideoFile()
        val hasVideo = file.exists() && file.length() > 0L
        binding.videoEmptyIcon.visibility = if (activeTab == Tab.VIDEO && !hasVideo) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun startOrReloadVideoPreview() {
        if (!isTextureAvailable || activeTab != Tab.VIDEO) return
        val file = prefs.activeVideoFile()
        if (!file.exists() || file.length() == 0L) {
            releaseVideoPreviewPlayer()
            refreshVideoEmptyState()
            return
        }

        binding.videoEmptyIcon.visibility = View.GONE
        val player = previewPlayer ?: ExoPlayer.Builder(this).build().also { newPlayer ->
            newPlayer.addListener(previewPlayerListener)
            newPlayer.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            newPlayer.repeatMode = Player.REPEAT_MODE_ALL
            previewPlayer = newPlayer
        }

        player.volume = if (prefs.isVideoMuted) 0f else 1f
        player.setVideoTextureView(binding.videoTextureView)
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
    }

    private fun applyTextureCenterCrop(videoW: Int, videoH: Int) {
        val viewW = binding.videoTextureView.width.toFloat()
        val viewH = binding.videoTextureView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return

        val preScaleX = viewW / videoW.toFloat()
        val preScaleY = viewH / videoH.toFloat()
        val targetScale = max(preScaleX, preScaleY)
        val sx = targetScale / preScaleX
        val sy = targetScale / preScaleY
        val matrix = Matrix().apply {
            setScale(sx, sy, viewW / 2f, viewH / 2f)
        }
        binding.videoTextureView.setTransform(matrix)
    }

    private fun releaseVideoPreviewPlayer() {
        val player = previewPlayer ?: return
        previewPlayer = null
        runCatching { player.removeListener(previewPlayerListener) }
        runCatching { player.clearVideoTextureView(binding.videoTextureView) }
        runCatching { player.stop() }
        runCatching { player.release() }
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
