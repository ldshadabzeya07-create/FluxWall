package com.fluxwall.app.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File

enum class ClockColorPreset(
    val id: Int,
    val label: String,
    val fillColor: Int,
    val strokeColor: Int,
    val swatchColor: Int
) {
    FROSTED_WHITE(0, "Frosted White", 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFF8FAFC.toInt()),
    ICE_CYAN(1, "Ice Cyan", 0xFFA5F3FC.toInt(), 0xFFE0F2FE.toInt(), 0xFF38BDF8.toInt()),
    SOFT_GOLD(2, "Soft Gold", 0xFFFDE68A.toInt(), 0xFFFEF3C7.toInt(), 0xFFFBBF24.toInt()),
    WARM_PINK(3, "Warm Pink", 0xFFFBCFE8.toInt(), 0xFFFCE7F3.toInt(), 0xFFF472B6.toInt());

    companion object {
        fun fromId(id: Int): ClockColorPreset = entries.firstOrNull { it.id == id } ?: FROSTED_WHITE
    }
}

data class DepthClockConfig(
    val scale: Float,
    val verticalPos: Float,
    val opacity: Float,
    val preset: ClockColorPreset,
    val is24Hour: Boolean,
    val hasForegroundCutout: Boolean,
    val updatedAt: Long
)

class PrefsManager(context: Context) {

    private val appContext = context.applicationContext
    val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isVideoMuted: Boolean
        get() = prefs.getBoolean(KEY_VIDEO_MUTED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_VIDEO_MUTED, value).apply()
        }

    var videoUpdatedAt: Long
        get() = prefs.getLong(KEY_VIDEO_UPDATED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_VIDEO_UPDATED_AT, value).apply()
        }

    var clockScale: Float
        get() = prefs.getFloat(KEY_CLOCK_SCALE, 1.0f).coerceIn(0.65f, 1.35f)
        set(value) {
            prefs.edit().putFloat(KEY_CLOCK_SCALE, value.coerceIn(0.65f, 1.35f)).apply()
        }

    var clockVerticalPos: Float
        get() = prefs.getFloat(KEY_CLOCK_VERTICAL_POS, 0.24f).coerceIn(0.06f, 0.62f)
        set(value) {
            prefs.edit().putFloat(KEY_CLOCK_VERTICAL_POS, value.coerceIn(0.06f, 0.62f)).apply()
        }

    var clockOpacity: Float
        get() = prefs.getFloat(KEY_CLOCK_OPACITY, 0.72f).coerceIn(0.20f, 1.0f)
        set(value) {
            prefs.edit().putFloat(KEY_CLOCK_OPACITY, value.coerceIn(0.20f, 1.0f)).apply()
        }

    var clockColorPreset: ClockColorPreset
        get() = ClockColorPreset.fromId(prefs.getInt(KEY_CLOCK_COLOR_PRESET, 0))
        set(value) {
            prefs.edit().putInt(KEY_CLOCK_COLOR_PRESET, value.id).apply()
        }

    var is24Hour: Boolean
        get() = prefs.getBoolean(KEY_CLOCK_IS_24H, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CLOCK_IS_24H, value).apply()
        }

    var depthHasForeground: Boolean
        get() = prefs.getBoolean(KEY_DEPTH_HAS_FG, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DEPTH_HAS_FG, value).apply()
        }

    var depthUpdatedAt: Long
        get() = prefs.getLong(KEY_DEPTH_UPDATED_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_DEPTH_UPDATED_AT, value).apply()
        }

    fun getDepthConfig(): DepthClockConfig = DepthClockConfig(
        scale = clockScale,
        verticalPos = clockVerticalPos,
        opacity = clockOpacity,
        preset = clockColorPreset,
        is24Hour = is24Hour,
        hasForegroundCutout = depthHasForeground,
        updatedAt = depthUpdatedAt
    )

    fun activeVideoFile(): File = File(appContext.filesDir, VIDEO_FILENAME)

    fun depthBgFile(): File = File(appContext.filesDir, DEPTH_BG_FILENAME)

    fun depthFgFile(): File = File(appContext.filesDir, DEPTH_FG_FILENAME)

    companion object {
        const val PREFS_NAME = "fluxwall_prefs"
        const val VIDEO_FILENAME = "active_video.mp4"
        const val DEPTH_BG_FILENAME = "depth_bg.png"
        const val DEPTH_FG_FILENAME = "depth_fg.png"

        const val KEY_VIDEO_MUTED = "video_muted"
        const val KEY_VIDEO_UPDATED_AT = "video_updated_at"
        const val KEY_CLOCK_SCALE = "clock_scale"
        const val KEY_CLOCK_VERTICAL_POS = "clock_vertical_pos"
        const val KEY_CLOCK_OPACITY = "clock_opacity"
        const val KEY_CLOCK_COLOR_PRESET = "clock_color_preset"
        const val KEY_CLOCK_IS_24H = "clock_is_24h"
        const val KEY_DEPTH_HAS_FG = "depth_has_fg"
        const val KEY_DEPTH_UPDATED_AT = "depth_updated_at"

        const val ACTION_VIDEO_UPDATED = "com.fluxwall.app.ACTION_VIDEO_UPDATED"
        const val ACTION_VIDEO_AUDIO_CHANGED = "com.fluxwall.app.ACTION_VIDEO_AUDIO_CHANGED"
        const val ACTION_DEPTH_UPDATED = "com.fluxwall.app.ACTION_DEPTH_UPDATED"
    }
}
