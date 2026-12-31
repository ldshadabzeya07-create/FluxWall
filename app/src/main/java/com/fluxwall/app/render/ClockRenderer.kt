package com.fluxwall.app.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.fluxwall.app.data.ClockStyle
import com.fluxwall.app.data.StudioConfig
import com.fluxwall.app.data.UnlockAnimStyle
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared high-precision vector Canvas clock renderer used across:
 *   - Live Interactive Studio Preview
 *   - 3D Depth Photo Wallpaper
 *   - Video + Clock Overlay Wallpaper
 *   - Built-in AMOLED Black Hole Wallpaper
 */
class ClockRenderer {

    private val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val condensedNormal = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
    private val ultraThin = Typeface.create("sans-serif-thin", Typeface.NORMAL)

    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = condensedNormal
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
        isFakeBoldText = true
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.FILL
        fontFeatureSettings = "tnum"
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        fontFeatureSettings = "tnum"
    }

    private val dialTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    private val pillRect = RectF()

    fun draw(
        canvas: Canvas,
        width: Int,
        height: Int,
        config: StudioConfig,
        overrideStyle: ClockStyle? = null,
        animProgress: Float = 1f,
        parallaxOffsetX: Float = 0f,
        parallaxOffsetY: Float = 0f,
        orbitalPhaseDeg: Float = 0f,
        batteryPercent: Int = 82,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        if (width <= 0 || height <= 0) return

        try {
            val style = overrideStyle ?: config.clockStyle
            val p = animProgress.coerceIn(0f, 1f)
            val eased = 1f - (1f - p).pow(3)

            val cx = width * (0.14f + 0.72f * config.posX) + parallaxOffsetX
            val cy = height * (0.12f + 0.72f * config.posY) + parallaxOffsetY

            val effectiveOpacity = when (config.unlockAnimStyle) {
                UnlockAnimStyle.STRETCH_VERTICAL -> config.opacity * (0.25f + 0.75f * eased)
                else -> config.opacity * eased
            }.coerceIn(0.02f, 1f)

            canvas.save()
            when (config.unlockAnimStyle) {
                UnlockAnimStyle.FADE_SCALE -> {
                    val s = 0.86f + 0.14f * eased
                    canvas.scale(s, s, cx, cy)
                }
                UnlockAnimStyle.SLIDE_UP_FADE -> {
                    val dy = height * 0.055f * (1f - eased)
                    canvas.translate(0f, dy)
                }
                UnlockAnimStyle.STRETCH_VERTICAL -> {
                    val sy = 0.55f + 0.45f * eased
                    canvas.scale(1f, sy, cx, cy)
                }
            }

            val dateObj = Date(nowMillis)
            val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            val hourStr = SimpleDateFormat(if (config.is24Hour) "HH" else "hh", Locale.getDefault()).format(dateObj)
            val minStr = SimpleDateFormat("mm", Locale.getDefault()).format(dateObj)
            val fourDigits = "$hourStr$minStr"
            val dateUpper = SimpleDateFormat("MM-dd EEE", Locale.getDefault()).format(dateObj).uppercase(Locale.getDefault())
            val dateNumeric = SimpleDateFormat("MM.dd.yyyy", Locale.getDefault()).format(dateObj)

            when (style) {
                ClockStyle.ULTRA_TALL_BOLD -> drawTallEditorial(
                    canvas, width, cx, cy, fourDigits, dateUpper, config, effectiveOpacity,
                    isThin = false, stretchY = 1.85f, textScaleX = 0.78f
                )
                ClockStyle.ULTRA_THIN_TALL -> drawTallEditorial(
                    canvas, width, cx, cy, fourDigits, dateUpper, config, effectiveOpacity,
                    isThin = true, stretchY = 1.78f, textScaleX = 0.74f
                )
                ClockStyle.TWO_TONE_SPLIT -> drawTwoToneSplit(
                    canvas, width, cx, cy, hourStr, minStr, dateUpper, config, effectiveOpacity
                )
                ClockStyle.VERTICAL_90 -> drawVertical90(
                    canvas, width, cx, cy, fourDigits, dateNumeric, config, effectiveOpacity
                )
                ClockStyle.STACKED_2X2 -> drawStacked2x2(
                    canvas, width, cx, cy, hourStr, minStr, dateUpper, config, effectiveOpacity
                )
                ClockStyle.HOLLOW_OUTLINE -> drawHollowOutline(
                    canvas, width, cx, cy, fourDigits, dateUpper, config, effectiveOpacity
                )
                ClockStyle.ORBITAL_DIAL -> drawOrbitalDial(
                    canvas, width, height, cx, cy, hourStr, minStr,
                    cal.get(Calendar.MINUTE), dateUpper, batteryPercent,
                    orbitalPhaseDeg, config, effectiveOpacity
                )
            }

            canvas.restore()
        } catch (_: Exception) {
            // Protect WallpaperService surface against transient text/paint errors
        }
    }

    private fun drawTallEditorial(
        canvas: Canvas,
        width: Int,
        cx: Float,
        cy: Float,
        digits: String,
        dateLabel: String,
        config: StudioConfig,
        opacity: Float,
        isThin: Boolean,
        stretchY: Float,
        textScaleX: Float
    ) {
        fillPaint.typeface = if (isThin) ultraThin else condensedBold
        strokePaint.typeface = fillPaint.typeface
        fillPaint.textScaleX = textScaleX
        strokePaint.textScaleX = textScaleX
        fillPaint.textSkewX = 0f
        strokePaint.textSkewX = 0f
        fillPaint.letterSpacing = if (isThin) -0.02f else -0.03f
        strokePaint.letterSpacing = fillPaint.letterSpacing

        var textSize = width * 0.36f * config.scale
        fillPaint.textSize = textSize
        val targetW = width * 0.78f * config.scale.coerceAtMost(1.12f)
        val measured = fillPaint.measureText(digits)
        if (measured > 0f) {
            textSize *= (targetW / measured)
        }
        fillPaint.textSize = textSize
        strokePaint.textSize = textSize

        val fm = fillPaint.fontMetrics
        val rawCap = -(fm.ascent + fm.descent * 0.2f)
        val stretchedCap = rawCap * stretchY
        val dateSize = (width * 0.042f * config.scale.coerceIn(0.8f, 1.15f)).coerceAtLeast(14f)

        val dateBaselineY = cy - stretchedCap * 0.5f - dateSize * 0.38f
        val clockBaselineY = cy + stretchedCap * 0.48f

        val baseColor = config.color.primaryColor
        val r = Color.red(baseColor)
        val g = Color.green(baseColor)
        val b = Color.blue(baseColor)
        val shadowAlpha = (opacity * 120f).roundToInt().coerceIn(0, 140)

        if (config.showDate) {
            drawDateLine(canvas, width, cx, dateBaselineY, dateSize, dateLabel, baseColor, opacity, shadowAlpha)
        }

        canvas.save()
        canvas.scale(1f, stretchY, cx, clockBaselineY)
        val topAlpha = (opacity * (if (isThin) 240f else 235f)).roundToInt().coerceIn(16, 250)
        val botAlpha = (opacity * (if (isThin) 185f else 155f)).roundToInt().coerceIn(12, 200)
        fillPaint.shader = LinearGradient(
            0f,
            clockBaselineY - rawCap,
            0f,
            clockBaselineY,
            Color.argb(topAlpha, r, g, b),
            Color.argb(botAlpha, r, g, b),
            Shader.TileMode.CLAMP
        )
        fillPaint.setShadowLayer(width * 0.020f, 0f, width * 0.008f, Color.argb(shadowAlpha, 0, 0, 0))
        canvas.drawText(digits, cx, clockBaselineY, fillPaint)

        strokePaint.shader = null
        strokePaint.color = Color.argb((opacity * 245f).roundToInt().coerceIn(24, 255), r, g, b)
        strokePaint.strokeWidth = if (isThin) (width * 0.0022f).coerceAtLeast(1.2f) else (width * 0.0038f).coerceAtLeast(2.0f)
        canvas.drawText(digits, cx, clockBaselineY, strokePaint)
        canvas.restore()
        fillPaint.shader = null
    }

    private fun drawTwoToneSplit(
        canvas: Canvas,
        width: Int,
        cx: Float,
        cy: Float,
        hours: String,
        minutes: String,
        dateLabel: String,
        config: StudioConfig,
        opacity: Float
    ) {
        fillPaint.typeface = condensedBold
        strokePaint.typeface = condensedBold
        fillPaint.textScaleX = 0.80f
        strokePaint.textScaleX = 0.80f
        fillPaint.textSkewX = 0f
        strokePaint.textSkewX = 0f
        fillPaint.letterSpacing = -0.025f
        strokePaint.letterSpacing = -0.025f

        val combined = "$hours$minutes"
        var textSize = width * 0.34f * config.scale
        fillPaint.textSize = textSize
        val targetW = width * 0.80f * config.scale.coerceAtMost(1.12f)
        val measuredAll = fillPaint.measureText(combined)
        if (measuredAll > 0f) {
            textSize *= (targetW / measuredAll)
        }
        fillPaint.textSize = textSize
        strokePaint.textSize = textSize

        val hoursW = fillPaint.measureText(hours)
        val minsW = fillPaint.measureText(minutes)
        val totalW = hoursW + minsW
        val hoursCx = cx - totalW / 2f + hoursW / 2f
        val minsCx = cx + totalW / 2f - minsW / 2f

        val stretchY = 1.55f
        val fm = fillPaint.fontMetrics
        val rawCap = -(fm.ascent + fm.descent * 0.2f)
        val stretchedCap = rawCap * stretchY
        val dateSize = (width * 0.042f * config.scale.coerceIn(0.8f, 1.15f)).coerceAtLeast(14f)
        val dateBaselineY = cy - stretchedCap * 0.5f - dateSize * 0.38f
        val clockBaselineY = cy + stretchedCap * 0.48f

        val pColor = config.color.primaryColor
        val sColor = config.color.splitAccentColor
        val shadowAlpha = (opacity * 125f).roundToInt().coerceIn(0, 140)

        if (config.showDate) {
            drawDateLine(canvas, width, cx, dateBaselineY, dateSize, dateLabel, pColor, opacity, shadowAlpha)
        }

        canvas.save()
        canvas.scale(1f, stretchY, cx, clockBaselineY)
        fillPaint.shader = null
        val alphaInt = (opacity * 245f).roundToInt().coerceIn(20, 255)
        fillPaint.setShadowLayer(width * 0.020f, 0f, width * 0.008f, Color.argb(shadowAlpha, 0, 0, 0))

        fillPaint.color = Color.argb(alphaInt, Color.red(pColor), Color.green(pColor), Color.blue(pColor))
        canvas.drawText(hours, hoursCx, clockBaselineY, fillPaint)

        fillPaint.color = Color.argb(alphaInt, Color.red(sColor), Color.green(sColor), Color.blue(sColor))
        canvas.drawText(minutes, minsCx, clockBaselineY, fillPaint)

        strokePaint.strokeWidth = (width * 0.003f).coerceAtLeast(1.6f)
        strokePaint.color = Color.argb((opacity * 140f).roundToInt().coerceIn(16, 180), 255, 255, 255)
        canvas.drawText(hours, hoursCx, clockBaselineY, strokePaint)
        canvas.drawText(minutes, minsCx, clockBaselineY, strokePaint)
        canvas.restore()
    }

    private fun drawVertical90(
        canvas: Canvas,
        width: Int,
        cx: Float,
        cy: Float,
        digits: String,
        dateNumeric: String,
        config: StudioConfig,
        opacity: Float
    ) {
        fillPaint.typeface = condensedBold
        strokePaint.typeface = condensedBold
        fillPaint.textScaleX = 0.84f
        strokePaint.textScaleX = 0.84f
        fillPaint.textSkewX = 0f
        strokePaint.textSkewX = 0f
        fillPaint.letterSpacing = 0.02f
        strokePaint.letterSpacing = 0.02f

        val formatted = "${digits.substring(0, 2)}:${digits.substring(2, 4)}"
        val textSize = width * 0.34f * config.scale
        fillPaint.textSize = textSize
        strokePaint.textSize = textSize

        val fm = fillPaint.fontMetrics
        val rawCap = -(fm.ascent + fm.descent * 0.2f)
        val pColor = config.color.primaryColor
        val alphaInt = (opacity * 245f).roundToInt().coerceIn(20, 255)
        val shadowAlpha = (opacity * 120f).roundToInt().coerceIn(0, 140)

        canvas.save()
        canvas.rotate(-90f, cx, cy)
        fillPaint.shader = null
        fillPaint.color = Color.argb(alphaInt, Color.red(pColor), Color.green(pColor), Color.blue(pColor))
        fillPaint.setShadowLayer(width * 0.02f, 0f, width * 0.008f, Color.argb(shadowAlpha, 0, 0, 0))
        canvas.drawText(formatted, cx, cy + rawCap * 0.4f, fillPaint)

        strokePaint.color = Color.argb((opacity * 220f).roundToInt().coerceIn(20, 240), Color.red(pColor), Color.green(pColor), Color.blue(pColor))
        strokePaint.strokeWidth = (width * 0.0032f).coerceAtLeast(1.8f)
        canvas.drawText(formatted, cx, cy + rawCap * 0.4f, strokePaint)
        canvas.restore()

        if (config.showDate) {
            val dateSize = (width * 0.042f * config.scale.coerceIn(0.8f, 1.15f)).coerceAtLeast(14f)
            val rotatedSpan = fillPaint.measureText(formatted) * 0.55f
            drawDateLine(canvas, width, cx, cy + rotatedSpan + dateSize * 1.1f, dateSize, dateNumeric, pColor, opacity, shadowAlpha)
        }
    }

    private fun drawStacked2x2(
        canvas: Canvas,
        width: Int,
        cx: Float,
        cy: Float,
        hours: String,
        minutes: String,
        dateLabel: String,
        config: StudioConfig,
        opacity: Float
    ) {
        fillPaint.typeface = condensedBold
        strokePaint.typeface = condensedBold
        fillPaint.textScaleX = 0.88f
        strokePaint.textScaleX = 0.88f
        fillPaint.textSkewX = 0f
        strokePaint.textSkewX = 0f
        fillPaint.letterSpacing = -0.02f
        strokePaint.letterSpacing = -0.02f

        val textSize = width * 0.42f * config.scale
        fillPaint.textSize = textSize
        strokePaint.textSize = textSize

        val fm = fillPaint.fontMetrics
        val cap = -(fm.ascent + fm.descent * 0.2f)
        val lineGap = cap * 0.14f
        val topBaseline = cy - lineGap * 0.5f
        val botBaseline = cy + cap + lineGap * 0.5f

        val pColor = config.color.primaryColor
        val r = Color.red(pColor)
        val g = Color.green(pColor)
        val b = Color.blue(pColor)
        val shadowAlpha = (opacity * 120f).roundToInt().coerceIn(0, 140)
        val dateSize = (width * 0.040f * config.scale.coerceIn(0.8f, 1.15f)).coerceAtLeast(14f)

        if (config.showDate) {
            drawDateLine(canvas, width, cx, topBaseline - cap - dateSize * 0.45f, dateSize, dateLabel, pColor, opacity, shadowAlpha)
        }

        fillPaint.shader = null
        fillPaint.color = Color.argb((opacity * 238f).roundToInt().coerceIn(20, 250), r, g, b)
        fillPaint.setShadowLayer(width * 0.022f, 0f, width * 0.008f, Color.argb(shadowAlpha, 0, 0, 0))
        canvas.drawText(hours, cx, topBaseline, fillPaint)
        canvas.drawText(minutes, cx, botBaseline, fillPaint)

        strokePaint.color = Color.argb((opacity * 235f).roundToInt().coerceIn(20, 255), r, g, b)
        strokePaint.strokeWidth = (width * 0.0036f).coerceAtLeast(1.8f)
        canvas.drawText(hours, cx, topBaseline, strokePaint)
        canvas.drawText(minutes, cx, botBaseline, strokePaint)
    }

    private fun drawHollowOutline(
        canvas: Canvas,
        width: Int,
        cx: Float,
        cy: Float,
        digits: String,
        dateLabel: String,
        config: StudioConfig,
        opacity: Float
    ) {
        fillPaint.typeface = condensedBold
        strokePaint.typeface = condensedBold
        fillPaint.textScaleX = 0.78f
        strokePaint.textScaleX = 0.78f
        fillPaint.textSkewX = -0.10f
        strokePaint.textSkewX = -0.10f
        fillPaint.letterSpacing = -0.02f
        strokePaint.letterSpacing = -0.02f

        var textSize = width * 0.36f * config.scale
        strokePaint.textSize = textSize
        val targetW = width * 0.80f * config.scale.coerceAtMost(1.12f)
        val measured = strokePaint.measureText(digits)
        if (measured > 0f) {
            textSize *= (targetW / measured)
        }
        fillPaint.textSize = textSize
        strokePaint.textSize = textSize

        val stretchY = 1.68f
        val fm = strokePaint.fontMetrics
        val rawCap = -(fm.ascent + fm.descent * 0.2f)
        val stretchedCap = rawCap * stretchY
        val dateSize = (width * 0.042f * config.scale.coerceIn(0.8f, 1.15f)).coerceAtLeast(14f)
        val dateBaselineY = cy - stretchedCap * 0.5f - dateSize * 0.38f
        val clockBaselineY = cy + stretchedCap * 0.48f

        val pColor = config.color.primaryColor
        val r = Color.red(pColor)
        val g = Color.green(pColor)
        val b = Color.blue(pColor)
        val shadowAlpha = (opacity * 115f).roundToInt().coerceIn(0, 140)

        if (config.showDate) {
            drawDateLine(canvas, width, cx, dateBaselineY, dateSize, dateLabel, pColor, opacity, shadowAlpha)
        }

        canvas.save()
        canvas.scale(1f, stretchY, cx, clockBaselineY)
        fillPaint.shader = null
        fillPaint.color = Color.argb((opacity * 36f).roundToInt().coerceIn(0, 55), r, g, b)
        fillPaint.clearShadowLayer()
        canvas.drawText(digits, cx, clockBaselineY, fillPaint)

        strokePaint.color = Color.argb((opacity * 250f).roundToInt().coerceIn(30, 255), r, g, b)
        strokePaint.strokeWidth = (width * 0.0075f).coerceAtLeast(3.0f)
        strokePaint.setShadowLayer(width * 0.018f, 0f, width * 0.006f, Color.argb(shadowAlpha, 0, 0, 0))
        canvas.drawText(digits, cx, clockBaselineY, strokePaint)
        strokePaint.clearShadowLayer()
        canvas.restore()
    }

    private fun drawOrbitalDial(
        canvas: Canvas,
        width: Int,
        height: Int,
        cx: Float,
        cy: Float,
        hours: String,
        minutes: String,
        minuteValue: Int,
        dateLabel: String,
        batteryPercent: Int,
        orbitalPhaseDeg: Float,
        config: StudioConfig,
        opacity: Float
    ) {
        val baseRadius = min(width, height) * 0.275f * config.scale
        val pColor = config.color.primaryColor
        val r = Color.red(pColor)
        val g = Color.green(pColor)
        val b = Color.blue(pColor)
        val accent = config.color.splitAccentColor

        // Rotating 60-tick orbital compass dial
        dialTickPaint.color = Color.argb((opacity * 175f).roundToInt().coerceIn(24, 210), r, g, b)
        for (i in 0 until 60) {
            val isMajor = i % 5 == 0
            val angleRad = Math.toRadians((i * 6.0) + orbitalPhaseDeg - 90.0)
            val innerR = baseRadius * (if (isMajor) 0.87f else 0.92f)
            val outerR = baseRadius
            dialTickPaint.strokeWidth = if (isMajor) (width * 0.0045f).coerceAtLeast(2.2f) else (width * 0.0022f).coerceAtLeast(1.1f)
            dialTickPaint.alpha = (opacity * (if (isMajor) 220f else 115f)).roundToInt().coerceIn(16, 240)
            val x1 = cx + (cos(angleRad) * innerR).toFloat()
            val y1 = cy + (sin(angleRad) * innerR).toFloat()
            val x2 = cx + (cos(angleRad) * outerR).toFloat()
            val y2 = cy + (sin(angleRad) * outerR).toFloat()
            canvas.drawLine(x1, y1, x2, y2, dialTickPaint)
        }

        // Bold Hours centered inside dial
        fillPaint.typeface = condensedBold
        fillPaint.textScaleX = 0.86f
        fillPaint.textSkewX = 0f
        fillPaint.letterSpacing = -0.02f
        fillPaint.shader = null
        fillPaint.textSize = baseRadius * 0.72f
        val fm = fillPaint.fontMetrics
        val cap = -(fm.ascent + fm.descent * 0.2f)
        fillPaint.color = Color.argb((opacity * 245f).roundToInt().coerceIn(24, 255), r, g, b)
        fillPaint.setShadowLayer(width * 0.018f, 0f, width * 0.006f, Color.argb((opacity * 120f).roundToInt(), 0, 0, 0))
        canvas.drawText(hours, cx, cy + cap * 0.45f, fillPaint)

        // Orbiting pill-highlighted minutes around the dial
        val minAngleRad = Math.toRadians((minuteValue * 6.0) - 90.0)
        val orbitR = baseRadius * 0.94f
        val pillCx = cx + (cos(minAngleRad) * orbitR).toFloat()
        val pillCy = cy + (sin(minAngleRad) * orbitR).toFloat()
        val pillW = baseRadius * 0.44f
        val pillH = baseRadius * 0.27f
        pillRect.set(pillCx - pillW / 2f, pillCy - pillH / 2f, pillCx + pillW / 2f, pillCy + pillH / 2f)

        pillPaint.color = Color.argb((opacity * 235f).roundToInt().coerceIn(30, 245), Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillPaint)

        pillStrokePaint.color = Color.argb((opacity * 255f).roundToInt().coerceIn(40, 255), 255, 255, 255)
        pillStrokePaint.strokeWidth = (width * 0.0028f).coerceAtLeast(1.4f)
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillStrokePaint)

        // Contrast text inside minute pill
        val lum = (0.299f * Color.red(accent) + 0.587f * Color.green(accent) + 0.114f * Color.blue(accent)) / 255f
        val pillTextColor = if (lum > 0.6f) Color.BLACK else Color.WHITE
        fillPaint.textSize = pillH * 0.62f
        val minFm = fillPaint.fontMetrics
        val minCap = -(minFm.ascent + minFm.descent * 0.2f)
        fillPaint.clearShadowLayer()
        fillPaint.color = Color.argb((opacity * 250f).roundToInt().coerceIn(40, 255), Color.red(pillTextColor), Color.green(pillTextColor), Color.blue(pillTextColor))
        canvas.drawText(minutes, pillCx, pillCy + minCap * 0.44f, fillPaint)

        // Subtle Date + Live Battery % cleanly below dial
        val infoSize = (baseRadius * 0.155f).coerceAtLeast(14f)
        val infoText = if (config.showDate) "$dateLabel  •  ${batteryPercent}%" else "${batteryPercent}%"
        drawDateLine(
            canvas, width, cx, cy + baseRadius + infoSize * 1.65f,
            infoSize, infoText, pColor, opacity * 0.92f,
            (opacity * 110f).roundToInt().coerceIn(0, 120)
        )
    }

    private fun drawDateLine(
        canvas: Canvas,
        width: Int,
        cx: Float,
        baselineY: Float,
        size: Float,
        text: String,
        baseColor: Int,
        opacity: Float,
        shadowAlpha: Int
    ) {
        datePaint.textSize = size
        datePaint.color = Color.argb(
            (opacity * 230f).roundToInt().coerceIn(24, 245),
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor)
        )
        datePaint.setShadowLayer(width * 0.01f, 0f, width * 0.004f, Color.argb(shadowAlpha, 0, 0, 0))
        canvas.drawText(text, cx, baselineY, datePaint)
    }
}
