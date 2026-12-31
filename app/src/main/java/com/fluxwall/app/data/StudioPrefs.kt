package com.fluxwall.app.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File

enum class StudioMode(val id: Int, val label: String) {
    PHOTO_DEPTH(0, "Photo Depth"),
    VIDEO_CLOCK(1, "Video + Clock"),
    BLACK_HOLE(2, "Black Hole");

    companion object {
        fun fromId(id: Int): StudioMode = entries.firstOrNull { it.id == id } ?: PHOTO_DEPTH
    }
}

enum class ClockStyle(val id: Int, val label: String) {
    ULTRA_TALL_BOLD(0, "Tall Bold"),
    ULTRA_THIN_TALL(1, "Tall Thin"),
    TWO_TONE_SPLIT(2, "Split Tone"),
    VERTICAL_90(3, "Vertical 90°"),
    STACKED_2X2(4, "Stacked 2×2"),
    HOLLOW_OUTLINE(5, "Outline"),
    ORBITAL_DIAL(6, "Orbital Dial");

    companion object {
        fun fromId(id: Int): ClockStyle = entries.firstOrNull { it.id == id } ?: ULTRA_TALL_BOLD
    }
}

enum class ClockColor(
    val id: Int,
    val label: String,
    val primaryColor: Int,
    val splitAccentColor: Int
) {
    WHITE(0, "White", 0xFFFFFFFF.toInt(), 0xFF00E5FF.toInt()),
    BLACK(1, "Black", 0xFF0A0A0A.toInt(), 0xFFFFFFFF.toInt()),
    CYAN(2, "Cyan", 0xFF00E5FF.toInt(), 0xFFFFFFFF.toInt()),
    CRIMSON(3, "Crimson", 0xFFFF2E54.toInt(), 0xFFFFFFFF.toInt()),
    GOLD(4, "Warm Gold", 0xFFFFD166.toInt(), 0xFFFFFFFF.toInt()),
    SILVER(5, "Soft Silver", 0xFFD1D5DB.toInt(), 0xFF00E5FF.toInt());

    companion object {
        fun fromId(id: Int): ClockColor = entries.firstOrNull { it.id == id } ?: WHITE
    }
}

enum class UnlockAnimStyle(val id: Int, val label: String) {
    FADE_SCALE(0, "Fade & Scale"),
    SLIDE_UP_FADE(1, "Slide Up & Fade"),
    STRETCH_VERTICAL(2, "Stretch Vertical");

    companion object {
        fun fromId(id: Int): UnlockAnimStyle = entries.firstOrNull { it.id == id } ?: FADE_SCALE
    }
}

data class StudioConfig(
    val mode: StudioMode,
    val clockStyle: ClockStyle,
    val blackHoleStyle: ClockStyle,
    val scale: Float,
    val posX: Float,
    val posY: Float,
    val opacity: Float,
    val color: ClockColor,
    val is24Hour: Boolean,
    val showDate: Boolean,
    val unlockAnimEnabled: Boolean,
    val unlockAnimStyle: UnlockAnimStyle,
    val unlockAnimSpeed: Float,
    val gyroParallaxEnabled: Boolean,
    val isVideoMuted: Boolean,
    val videoClockOverlayEnabled: Boolean,
    val hasForegroundCutout: Boolean,
    val depthUpdatedAt: Long,
    val videoUpdatedAt: Long
)

class StudioPrefs(context: Context) {

    private val appContext = context.applicationContext
    val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var studioMode: StudioMode
        get() = StudioMode.fromId(prefs.getInt(KEY_STUDIO_MODE, StudioMode.PHOTO_DEPTH.id))
        set(value) = prefs.edit().putInt(KEY_STUDIO_MODE, value.id).apply()

    var clockStyle: ClockStyle
        get() = ClockStyle.fromId(prefs.getInt(KEY_CLOCK_STYLE, ClockStyle.ULTRA_TALL_BOLD.id))
        set(value) = prefs.edit().putInt(KEY_CLOCK_STYLE, value.id).apply()

    var blackHoleStyle: ClockStyle
        get() = ClockStyle.fromId(prefs.getInt(KEY_BLACK_HOLE_STYLE, ClockStyle.ORBITAL_DIAL.id))
        set(value) = prefs.edit().putInt(KEY_BLACK_HOLE_STYLE, value.id).apply()

    var clockScale: Float
        get() = prefs.getFloat(KEY_CLOCK_SCALE, 1.0f).coerceIn(0.60f, 1.40f)
        set(value) = prefs.edit().putFloat(KEY_CLOCK_SCALE, value.coerceIn(0.60f, 1.40f)).apply()

    var clockPosX: Float
        get() = prefs.getFloat(KEY_CLOCK_POS_X, 0.50f).coerceIn(0.0f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_CLOCK_POS_X, value.coerceIn(0.0f, 1.0f)).apply()

    var clockPosY: Float
        get() = prefs.getFloat(KEY_CLOCK_POS_Y, 0.26f).coerceIn(0.0f, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_CLOCK_POS_Y, value.coerceIn(0.0f, 1.0f)).apply()

    var clockOpacity: Float
        get() = prefs.getFloat(KEY_CLOCK_OPACITY, 0.85f).coerceIn(0.30f, 1.00f)
        set(value) = prefs.edit().putFloat(KEY_CLOCK_OPACITY, value.coerceIn(0.30f, 1.00f)).apply()

    var clockColor: ClockColor
        get() = ClockColor.fromId(prefs.getInt(KEY_CLOCK_COLOR, ClockColor.WHITE.id))
        set(value) = prefs.edit().putInt(KEY_CLOCK_COLOR, value.id).apply()

    var is24Hour: Boolean
        get() = prefs.getBoolean(KEY_CLOCK_IS_24H, false)
        set(value) = prefs.edit().putBoolean(KEY_CLOCK_IS_24H, value).apply()

    var showDate: Boolean
        get() = prefs.getBoolean(KEY_SHOW_DATE, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_DATE, value).apply()

    var unlockAnimEnabled: Boolean
        get() = prefs.getBoolean(KEY_UNLOCK_ANIM_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_UNLOCK_ANIM_ENABLED, value).apply()

    var unlockAnimStyle: UnlockAnimStyle
        get() = UnlockAnimStyle.fromId(prefs.getInt(KEY_UNLOCK_ANIM_STYLE, UnlockAnimStyle.FADE_SCALE.id))
        set(value) = prefs.edit().putInt(KEY_UNLOCK_ANIM_STYLE, value.id).apply()

    var unlockAnimSpeed: Float
        get() = prefs.getFloat(KEY_UNLOCK_ANIM_SPEED, 1.0f).coerceIn(0.50f, 2.00f)
        set(value) = prefs.edit().putFloat(KEY_UNLOCK_ANIM_SPEED, value.coerceIn(0.50f, 2.00f)).apply()

    var gyroParallaxEnabled: Boolean
        get() = prefs.getBoolean(KEY_GYRO_PARALLAX, true)
        set(value) = prefs.edit().putBoolean(KEY_GYRO_PARALLAX, value).apply()

    var isVideoMuted: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_MUTED, true)
        set(value) = prefs.edit().putBoolean(KEY_VIDEO_MUTED, value).apply()

    var videoClockOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_CLOCK_OVERLAY, true)
        set(value) = prefs.edit().putBoolean(KEY_VIDEO_CLOCK_OVERLAY, value).apply()

    var depthHasForeground: Boolean
        get() = prefs.getBoolean(KEY_DEPTH_HAS_FG, false)
        set(value) = prefs.edit().putBoolean(KEY_DEPTH_HAS_FG, value).apply()

    var depthUpdatedAt: Long
        get() = prefs.getLong(KEY_DEPTH_UPDATED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_DEPTH_UPDATED_AT, value).apply()

    var videoUpdatedAt: Long
        get() = prefs.getLong(KEY_VIDEO_UPDATED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_VIDEO_UPDATED_AT, value).apply()

    fun resetClockDefaults() {
        prefs.edit()
            .putFloat(KEY_CLOCK_SCALE, 1.0f)
            .putFloat(KEY_CLOCK_POS_X, 0.50f)
            .putFloat(KEY_CLOCK_POS_Y, 0.26f)
            .putFloat(KEY_CLOCK_OPACITY, 0.85f)
            .apply()
    }

    fun getConfig(): StudioConfig = StudioConfig(
        mode = studioMode,
        clockStyle = clockStyle,
        blackHoleStyle = blackHoleStyle,
        scale = clockScale,
        posX = clockPosX,
        posY = clockPosY,
        opacity = clockOpacity,
        color = clockColor,
        is24Hour = is24Hour,
        showDate = showDate,
        unlockAnimEnabled = unlockAnimEnabled,
        unlockAnimStyle = unlockAnimStyle,
        unlockAnimSpeed = unlockAnimSpeed,
        gyroParallaxEnabled = gyroParallaxEnabled,
        isVideoMuted = isVideoMuted,
        videoClockOverlayEnabled = videoClockOverlayEnabled,
        hasForegroundCutout = depthHasForeground,
        depthUpdatedAt = depthUpdatedAt,
        videoUpdatedAt = videoUpdatedAt
    )

    fun activeVideoFile(): File = File(appContext.filesDir, VIDEO_FILENAME)

    fun depthBgFile(): File = File(appContext.filesDir, DEPTH_BG_FILENAME)

    fun depthFgFile(): File = File(appContext.filesDir, DEPTH_FG_FILENAME)

    companion object {
        const val PREFS_NAME = "fluxwall_prefs"
        const val VIDEO_FILENAME = "active_video.mp4"
        const val DEPTH_BG_FILENAME = "depth_bg.png"
        const val DEPTH_FG_FILENAME = "depth_fg.png"

        const val KEY_STUDIO_MODE = "studio_mode"
        const val KEY_CLOCK_STYLE = "clock_style"
        const val KEY_BLACK_HOLE_STYLE = "black_hole_style"
        const val KEY_CLOCK_SCALE = "clock_scale"
        const val KEY_CLOCK_POS_X = "clock_pos_x"
        const val KEY_CLOCK_POS_Y = "clock_pos_y"
        const val KEY_CLOCK_OPACITY = "clock_opacity"
        const val KEY_CLOCK_COLOR = "clock_color"
        const val KEY_CLOCK_IS_24H = "clock_is_24h"
        const val KEY_SHOW_DATE = "show_date"
        const val KEY_UNLOCK_ANIM_ENABLED = "unlock_anim_enabled"
        const val KEY_UNLOCK_ANIM_STYLE = "unlock_anim_style"
        const val KEY_UNLOCK_ANIM_SPEED = "unlock_anim_speed"
        const val KEY_GYRO_PARALLAX = "gyro_parallax_enabled"
        const val KEY_VIDEO_MUTED = "video_muted"
        const val KEY_VIDEO_CLOCK_OVERLAY = "video_clock_overlay"
        const val KEY_DEPTH_HAS_FG = "depth_has_fg"
        const val KEY_DEPTH_UPDATED_AT = "depth_updated_at"
        const val KEY_VIDEO_UPDATED_AT = "video_updated_at"

        const val ACTION_VIDEO_UPDATED = "com.fluxwall.app.ACTION_VIDEO_UPDATED"
        const val ACTION_VIDEO_AUDIO_CHANGED = "com.fluxwall.app.ACTION_VIDEO_AUDIO_CHANGED"
        const val ACTION_DEPTH_UPDATED = "com.fluxwall.app.ACTION_DEPTH_UPDATED"
    }
}
