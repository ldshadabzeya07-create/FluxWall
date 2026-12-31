package com.fluxwall.app

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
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
import com.fluxwall.app.data.ClockColor
import com.fluxwall.app.data.ClockStyle
import com.fluxwall.app.data.StudioMode
import com.fluxwall.app.data.StudioPrefs
import com.fluxwall.app.data.UnlockAnimStyle
import com.fluxwall.app.data.VideoImporter
import com.fluxwall.app.databinding.ActivityMainBinding
import com.fluxwall.app.depth.DepthImageProcessor
import com.fluxwall.app.wallpaper.BlackHoleWallpaperService
import com.fluxwall.app.wallpaper.DepthClockWallpaperService
import com.fluxwall.app.wallpaper.VideoWallpaperService
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: StudioPrefs

    private var activeStudioTab = StudioTab.BASICS
    private var previewPlayer: ExoPlayer? = null
    private var isTextureAvailable = false

    private val styleButtons = mutableMapOf<ClockStyle, TextView>()
    private val animStyleButtons = mutableMapOf<UnlockAnimStyle, TextView>()

    private val clockRefreshHandler = Handler(Looper.getMainLooper())
    private val clockRefreshRunnable = object : Runnable {
        override fun run() {
            binding.studioPreviewView.invalidate()
            clockRefreshHandler.postDelayed(this, 15_000L)
        }
    }

    private enum class StudioTab { BASICS, TYPOGRAPHY, EFFECTS }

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
            binding.studioPreviewView.reloadDepthAssets()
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
        prefs = StudioPrefs(this)

        applyEdgeToEdgeInsets()
        applyRoundedPreviewClip()
        setupModeSwitcher()
        setupStudioTabs()
        setupPreviewSurface()
        setupBasicsControls()
        setupTypographyControls()
        setupEffectsControls()
        setupBottomActions()

        syncAllUiFromPrefs()
        applyModeUi(prefs.studioMode, reloadVideo = false)
        binding.studioPreviewView.reloadDepthAssets()
    }

    override fun onResume() {
        super.onResume()
        when (prefs.studioMode) {
            StudioMode.VIDEO_CLOCK -> startOrReloadVideoPreview()
            StudioMode.BLACK_HOLE -> binding.studioPreviewView.startBlackHoleLoop()
            StudioMode.PHOTO_DEPTH -> binding.studioPreviewView.invalidate()
        }
        clockRefreshHandler.postDelayed(clockRefreshRunnable, 15_000L)
    }

    override fun onPause() {
        clockRefreshHandler.removeCallbacks(clockRefreshRunnable)
        binding.studioPreviewView.stopBlackHoleLoop()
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

    private fun setupModeSwitcher() {
        binding.modePhotoDepth.setOnClickListener { switchStudioMode(StudioMode.PHOTO_DEPTH) }
        binding.modeVideoClock.setOnClickListener { switchStudioMode(StudioMode.VIDEO_CLOCK) }
        binding.modeBlackHole.setOnClickListener { switchStudioMode(StudioMode.BLACK_HOLE) }
    }

    private fun switchStudioMode(mode: StudioMode) {
        if (prefs.studioMode == mode) return
        prefs.studioMode = mode
        applyModeUi(mode, reloadVideo = true)
    }

    private fun applyModeUi(mode: StudioMode, reloadVideo: Boolean) {
        val modes = listOf(
            binding.modePhotoDepth to StudioMode.PHOTO_DEPTH,
            binding.modeVideoClock to StudioMode.VIDEO_CLOCK,
            binding.modeBlackHole to StudioMode.BLACK_HOLE
        )
        modes.forEach { (view, m) ->
            if (m == mode) {
                view.setBackgroundResource(R.drawable.bg_tab_selected)
                view.setTextColor(getColor(R.color.text_primary))
            } else {
                view.background = null
                view.setTextColor(getColor(R.color.text_secondary))
            }
        }

        binding.videoTypographyExtras.visibility =
            if (mode == StudioMode.VIDEO_CLOCK) View.VISIBLE else View.GONE

        when (mode) {
            StudioMode.PHOTO_DEPTH -> {
                releaseVideoPreviewPlayer()
                binding.videoTextureView.visibility = View.GONE
                binding.videoEmptyIcon.visibility = View.GONE
                binding.btnChooseMedia.visibility = View.VISIBLE
                binding.btnChooseMedia.setText(R.string.choose_photo)
                (binding.btnChooseMedia.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(6)
            }
            StudioMode.VIDEO_CLOCK -> {
                binding.videoTextureView.visibility = View.VISIBLE
                binding.btnChooseMedia.visibility = View.VISIBLE
                binding.btnChooseMedia.setText(R.string.choose_video)
                (binding.btnChooseMedia.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(6)
                refreshVideoEmptyState()
                if (reloadVideo) startOrReloadVideoPreview()
            }
            StudioMode.BLACK_HOLE -> {
                releaseVideoPreviewPlayer()
                binding.videoTextureView.visibility = View.GONE
                binding.videoEmptyIcon.visibility = View.GONE
                binding.btnChooseMedia.visibility = View.GONE
            }
        }

        updateStylePillsHighlight()
        binding.studioPreviewView.updateConfig(prefs.getConfig())
    }

    private fun setupStudioTabs() {
        binding.tabBasics.setOnClickListener { switchStudioTab(StudioTab.BASICS) }
        binding.tabTypography.setOnClickListener { switchStudioTab(StudioTab.TYPOGRAPHY) }
        binding.tabEffects.setOnClickListener { switchStudioTab(StudioTab.EFFECTS) }
    }

    private fun switchStudioTab(tab: StudioTab) {
        activeStudioTab = tab
        binding.groupBasics.visibility = if (tab == StudioTab.BASICS) View.VISIBLE else View.GONE
        binding.groupTypography.visibility = if (tab == StudioTab.TYPOGRAPHY) View.VISIBLE else View.GONE
        binding.groupEffects.visibility = if (tab == StudioTab.EFFECTS) View.VISIBLE else View.GONE

        val tabs = listOf(
            binding.tabBasics to StudioTab.BASICS,
            binding.tabTypography to StudioTab.TYPOGRAPHY,
            binding.tabEffects to StudioTab.EFFECTS
        )
        tabs.forEach { (view, t) ->
            if (t == tab) {
                view.setBackgroundResource(R.drawable.bg_tab_selected)
                view.setTextColor(getColor(R.color.text_primary))
            } else {
                view.background = null
                view.setTextColor(getColor(R.color.text_secondary))
            }
        }
    }

    private fun setupPreviewSurface() {
        binding.videoTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                isTextureAvailable = true
                if (prefs.studioMode == StudioMode.VIDEO_CLOCK) {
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

        binding.studioPreviewView.onPositionDragged = { newX, newY ->
            prefs.clockPosX = newX
            prefs.clockPosY = newY
            binding.sliderPosX.value = newX
            binding.labelPosXValue.text = "${(newX * 100f).roundToInt()}%"
            binding.sliderPosY.value = newY
            binding.labelPosYValue.text = "${(newY * 100f).roundToInt()}%"
        }

        binding.studioPreviewView.onTapWhenEmpty = {
            when (prefs.studioMode) {
                StudioMode.PHOTO_DEPTH -> if (!prefs.depthBgFile().exists()) openGalleryForCurrentMode()
                StudioMode.VIDEO_CLOCK -> if (!prefs.activeVideoFile().exists()) openGalleryForCurrentMode()
                StudioMode.BLACK_HOLE -> Unit
            }
        }
    }

    private fun setupBasicsControls() {
        binding.sliderFontSize.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockScale = value
            binding.labelSizeValue.text = "${(value * 100f).roundToInt()}%"
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.sliderPosX.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockPosX = value
            binding.labelPosXValue.text = "${(value * 100f).roundToInt()}%"
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.sliderPosY.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockPosY = value
            binding.labelPosYValue.text = "${(value * 100f).roundToInt()}%"
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.sliderOpacity.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.clockOpacity = value
            binding.labelOpacityValue.text = "${(value * 100f).roundToInt()}%"
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.btnResetBasics.setOnClickListener {
            prefs.resetClockDefaults()
            syncBasicsFromPrefs()
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }
    }

    private fun setupTypographyControls() {
        ClockStyle.entries.forEach { style ->
            val pill = buildOptionPill(style.label) {
                if (prefs.studioMode == StudioMode.BLACK_HOLE) {
                    prefs.blackHoleStyle = style
                } else {
                    prefs.clockStyle = style
                }
                updateStylePillsHighlight()
                binding.studioPreviewView.updateConfig(prefs.getConfig())
            }
            styleButtons[style] = pill
            binding.stylePillsContainer.addView(pill)
        }

        val selectColor: (ClockColor) -> Unit = { color ->
            prefs.clockColor = color
            syncColorSwatches()
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }
        binding.swatchWhite.setOnClickListener { selectColor(ClockColor.WHITE) }
        binding.swatchBlack.setOnClickListener { selectColor(ClockColor.BLACK) }
        binding.swatchCyan.setOnClickListener { selectColor(ClockColor.CYAN) }
        binding.swatchCrimson.setOnClickListener { selectColor(ClockColor.CRIMSON) }
        binding.swatchGold.setOnClickListener { selectColor(ClockColor.GOLD) }
        binding.swatchSilver.setOnClickListener { selectColor(ClockColor.SILVER) }

        binding.switch24Hour.setOnCheckedChangeListener { _, isChecked ->
            prefs.is24Hour = isChecked
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.switchShowDate.setOnCheckedChangeListener { _, isChecked ->
            prefs.showDate = isChecked
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.switchVideoOverlay.setOnCheckedChangeListener { _, isChecked ->
            prefs.videoClockOverlayEnabled = isChecked
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.switchMuteSound.setOnCheckedChangeListener { _, isChecked ->
            prefs.isVideoMuted = isChecked
            previewPlayer?.volume = if (isChecked) 0f else 1f
            sendBroadcast(Intent(StudioPrefs.ACTION_VIDEO_AUDIO_CHANGED).setPackage(packageName))
        }
    }

    private fun setupEffectsControls() {
        binding.switchUnlockAnim.setOnCheckedChangeListener { _, isChecked ->
            prefs.unlockAnimEnabled = isChecked
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.btnReplayAnim.setOnClickListener {
            binding.studioPreviewView.playUnlockAnimationPreview()
        }

        UnlockAnimStyle.entries.forEach { animStyle ->
            val pill = buildOptionPill(animStyle.label) {
                prefs.unlockAnimStyle = animStyle
                updateAnimStylePillsHighlight()
                binding.studioPreviewView.updateConfig(prefs.getConfig())
                binding.studioPreviewView.playUnlockAnimationPreview()
            }
            animStyleButtons[animStyle] = pill
            binding.animStylePillsContainer.addView(pill)
        }

        binding.sliderAnimSpeed.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.unlockAnimSpeed = value
            binding.labelAnimSpeedValue.text = String.format(Locale.US, "%.1fx", value)
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }

        binding.switchGyroParallax.setOnCheckedChangeListener { _, isChecked ->
            prefs.gyroParallaxEnabled = isChecked
            binding.studioPreviewView.updateConfig(prefs.getConfig())
        }
    }

    private fun setupBottomActions() {
        binding.btnChooseMedia.setOnClickListener { openGalleryForCurrentMode() }
        binding.btnSetWallpaper.setOnClickListener {
            when (prefs.studioMode) {
                StudioMode.PHOTO_DEPTH -> {
                    val bgFile = prefs.depthBgFile()
                    if (!bgFile.exists() || bgFile.length() == 0L) {
                        openGalleryForCurrentMode()
                        return@setOnClickListener
                    }
                    launchLiveWallpaperPicker(DepthClockWallpaperService::class.java)
                }
                StudioMode.VIDEO_CLOCK -> {
                    val videoFile = prefs.activeVideoFile()
                    if (!videoFile.exists() || videoFile.length() == 0L) {
                        openGalleryForCurrentMode()
                        return@setOnClickListener
                    }
                    launchLiveWallpaperPicker(VideoWallpaperService::class.java)
                }
                StudioMode.BLACK_HOLE -> {
                    launchLiveWallpaperPicker(BlackHoleWallpaperService::class.java)
                }
            }
        }
    }

    private fun openGalleryForCurrentMode() {
        when (prefs.studioMode) {
            StudioMode.PHOTO_DEPTH -> pickPhotoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
            StudioMode.VIDEO_CLOCK -> pickVideoLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
            StudioMode.BLACK_HOLE -> Unit
        }
    }

    private fun syncAllUiFromPrefs() {
        syncBasicsFromPrefs()
        syncColorSwatches()
        updateStylePillsHighlight()
        updateAnimStylePillsHighlight()

        binding.switch24Hour.isChecked = prefs.is24Hour
        binding.switchShowDate.isChecked = prefs.showDate
        binding.switchVideoOverlay.isChecked = prefs.videoClockOverlayEnabled
        binding.switchMuteSound.isChecked = prefs.isVideoMuted
        binding.switchUnlockAnim.isChecked = prefs.unlockAnimEnabled
        binding.sliderAnimSpeed.value = prefs.unlockAnimSpeed
        binding.labelAnimSpeedValue.text = String.format(Locale.US, "%.1fx", prefs.unlockAnimSpeed)
        binding.switchGyroParallax.isChecked = prefs.gyroParallaxEnabled
    }

    private fun syncBasicsFromPrefs() {
        binding.sliderFontSize.value = prefs.clockScale
        binding.labelSizeValue.text = "${(prefs.clockScale * 100f).roundToInt()}%"
        binding.sliderPosX.value = prefs.clockPosX
        binding.labelPosXValue.text = "${(prefs.clockPosX * 100f).roundToInt()}%"
        binding.sliderPosY.value = prefs.clockPosY
        binding.labelPosYValue.text = "${(prefs.clockPosY * 100f).roundToInt()}%"
        binding.sliderOpacity.value = prefs.clockOpacity
        binding.labelOpacityValue.text = "${(prefs.clockOpacity * 100f).roundToInt()}%"
    }

    private fun syncColorSwatches() {
        val selected = prefs.clockColor
        binding.labelColorName.text = selected.label
        val swatches = listOf(
            binding.swatchWhite to ClockColor.WHITE,
            binding.swatchBlack to ClockColor.BLACK,
            binding.swatchCyan to ClockColor.CYAN,
            binding.swatchCrimson to ClockColor.CRIMSON,
            binding.swatchGold to ClockColor.GOLD,
            binding.swatchSilver to ClockColor.SILVER
        )
        swatches.forEach { (view, color) ->
            val scale = if (color == selected) 1.2f else 0.92f
            view.scaleX = scale
            view.scaleY = scale
            view.alpha = if (color == selected) 1.0f else 0.6f
        }
    }

    private fun updateStylePillsHighlight() {
        val activeStyle = if (prefs.studioMode == StudioMode.BLACK_HOLE) {
            prefs.blackHoleStyle
        } else {
            prefs.clockStyle
        }
        styleButtons.forEach { (style, btn) ->
            if (style == activeStyle) {
                btn.setBackgroundResource(R.drawable.bg_tab_selected)
                btn.setTextColor(getColor(R.color.text_primary))
            } else {
                btn.setBackgroundResource(R.drawable.bg_secondary_glass_btn)
                btn.setTextColor(getColor(R.color.text_secondary))
            }
        }
    }

    private fun updateAnimStylePillsHighlight() {
        val active = prefs.unlockAnimStyle
        animStyleButtons.forEach { (style, btn) ->
            if (style == active) {
                btn.setBackgroundResource(R.drawable.bg_tab_selected)
                btn.setTextColor(getColor(R.color.text_primary))
            } else {
                btn.setBackgroundResource(R.drawable.bg_secondary_glass_btn)
                btn.setTextColor(getColor(R.color.text_secondary))
            }
        }
    }

    private fun buildOptionPill(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(32)
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun refreshVideoEmptyState() {
        val file = prefs.activeVideoFile()
        val hasVideo = file.exists() && file.length() > 0L
        binding.videoEmptyIcon.visibility =
            if (prefs.studioMode == StudioMode.VIDEO_CLOCK && !hasVideo) View.VISIBLE else View.GONE
    }

    private fun startOrReloadVideoPreview() {
        if (!isTextureAvailable || prefs.studioMode != StudioMode.VIDEO_CLOCK) return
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}
