package com.fluxwall.app.depth

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import com.fluxwall.app.data.DepthClockConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Renders the 3-layer 3D Depth Clock onto any Canvas:
 *   Layer 1 (Back):   depth_bg.png full-bleed center-cropped (or OLED gradient fallback)
 *   Layer 2 (Middle): Giant tall condensed frosted/translucent 3D clock + compact date line
 *   Layer 3 (Front):  depth_fg.png drawn cleanly over the clock for true 3D depth
 */
class DepthClockRenderer {

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawMatrix = Matrix()

    private val clockTypeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val dateTypeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = dateTypeface
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.06f
        isFakeBoldText = true
    }

    private val clockFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = clockTypeface
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
        textScaleX = 0.74f
        fontFeatureSettings = "tnum"
        letterSpacing = -0.03f
    }

    private val clockStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = clockTypeface
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        textScaleX = 0.74f
        fontFeatureSettings = "tnum"
        letterSpacing = -0.03f
    }

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        bgBitmap: Bitmap?,
        fgBitmap: Bitmap?,
        config: DepthClockConfig,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (width <= 0 || height <= 0) return

        // Layer 1: Background image or OLED gradient backdrop
        if (bgBitmap != null && !bgBitmap.isRecycled) {
            drawCenterCropped(canvas, bgBitmap, width, height)
        } else {
            drawDefaultOledBackdrop(canvas, width, height)
        }

        // Layer 2: Giant Tall Frosted 3D Clock + Date
        drawClockLayer(canvas, width, height, config, nowMillis)

        // Layer 3: Foreground Subject Cutout over the clock
        if (fgBitmap != null && !fgBitmap.isRecycled) {
            drawCenterCropped(canvas, fgBitmap, width, height)
        }
    }

    private fun drawCenterCropped(canvas: Canvas, bitmap: Bitmap, targetW: Int, targetH: Int) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = max(targetW / bw, targetH / bh)
        val dx = (targetW - bw * scale) / 2f
        val dy = (targetH - bh * scale) / 2f
        drawMatrix.reset()
        drawMatrix.setScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bitmap, drawMatrix, bitmapPaint)
    }

    private fun drawDefaultOledBackdrop(canvas: Canvas, width: Int, height: Int) {
        bgPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            height.toFloat(),
            intArrayOf(0xFF04060C.toInt(), 0xFF0D1322.toInt(), 0xFF05070D.toInt()),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        glowPaint.shader = RadialGradient(
            width * 0.5f,
            height * 0.42f,
            width * 0.72f,
            intArrayOf(0x4438BDF8, 0x186366F1, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glowPaint)
    }

    private fun drawClockLayer(
        canvas: Canvas,
        width: Int,
        height: Int,
        config: DepthClockConfig,
        nowMillis: Long
    ) {
        val date = Date(nowMillis)
        val timePattern = if (config.is24Hour) "HH:mm" else "h:mm"
        val timeText = SimpleDateFormat(timePattern, Locale.getDefault()).format(date)
        val dateText = SimpleDateFormat("MM-dd EEE", Locale.getDefault()).format(date)

        var clockTextSize = width * 0.34f * config.scale
        clockFillPaint.textSize = clockTextSize
        clockStrokePaint.textSize = clockTextSize

        // Keep wide 5-character times comfortably within 88% of viewport width
        val maxAllowedWidth = width * 0.88f
        val measuredClockWidth = clockFillPaint.measureText(timeText)
        if (measuredClockWidth > maxAllowedWidth && measuredClockWidth > 0f) {
            clockTextSize *= (maxAllowedWidth / measuredClockWidth)
            clockFillPaint.textSize = clockTextSize
            clockStrokePaint.textSize = clockTextSize
        }

        val dateTextSize = (clockTextSize * 0.145f).coerceAtLeast(width * 0.038f)
        datePaint.textSize = dateTextSize

        val clockFm = clockFillPaint.fontMetrics
        val clockCapHeight = -(clockFm.ascent + clockFm.descent * 0.25f)
        val topAnchorY = height * config.verticalPos
        val dateBaselineY = topAnchorY + dateTextSize
        val clockBaselineY = dateBaselineY + clockCapHeight * 0.96f + dateTextSize * 0.35f

        val fillAlpha = (config.opacity * 204f).roundToInt().coerceIn(24, 235)
        val bottomFillAlpha = (config.opacity * 128f).roundToInt().coerceIn(14, 175)
        val strokeAlpha = (config.opacity * 240f).roundToInt().coerceIn(45, 255)
        val shadowAlpha = (config.opacity * 115f).roundToInt().coerceIn(16, 130)

        val baseFill = config.preset.fillColor
        val r = Color.red(baseFill)
        val g = Color.green(baseFill)
        val b = Color.blue(baseFill)

        val topColor = Color.argb(fillAlpha, r, g, b)
        val bottomColor = Color.argb(bottomFillAlpha, r, g, b)
        val strokeBase = config.preset.strokeColor
        val strokeColor = Color.argb(
            strokeAlpha,
            Color.red(strokeBase),
            Color.green(strokeBase),
            Color.blue(strokeBase)
        )
        val dateColor = Color.argb(
            (config.opacity * 230f).roundToInt().coerceIn(40, 245),
            r,
            g,
            b
        )

        val centerX = width / 2f

        // Compact date line above the giant clock
        datePaint.color = dateColor
        datePaint.setShadowLayer(
            width * 0.012f,
            0f,
            width * 0.004f,
            Color.argb(shadowAlpha, 0, 0, 0)
        )
        canvas.drawText(dateText, centerX, dateBaselineY, datePaint)

        // Giant ultra-tall frosted glass digits
        clockFillPaint.shader = LinearGradient(
            0f,
            clockBaselineY - clockCapHeight,
            0f,
            clockBaselineY,
            topColor,
            bottomColor,
            Shader.TileMode.CLAMP
        )
        clockFillPaint.setShadowLayer(
            width * 0.026f,
            0f,
            width * 0.010f,
            Color.argb(shadowAlpha, 0, 0, 0)
        )
        canvas.drawText(timeText, centerX, clockBaselineY, clockFillPaint)

        // Crisp soft glass edge outline
        clockStrokePaint.color = strokeColor
        clockStrokePaint.strokeWidth = (width * 0.0045f).coerceAtLeast(1.8f)
        canvas.drawText(timeText, centerX, clockBaselineY, clockStrokePaint)
    }
}
