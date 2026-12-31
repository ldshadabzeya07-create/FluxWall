package com.fluxwall.app.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Procedural Interstellar-style white Black Hole event horizon & rotating accretion ring
 * rendered on a pure pitch-black (#000000) AMOLED canvas.
 */
class BlackHoleScene {

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sweepMatrix = Matrix()
    private val diskRect = RectF()

    fun draw(canvas: Canvas, width: Int, height: Int, centerX: Float, centerY: Float, phaseDeg: Float) {
        if (width <= 0 || height <= 0) return

        canvas.drawColor(Color.BLACK)

        val unit = min(width, height).toFloat()
        val horizonRadius = unit * 0.165f
        val haloRadius = unit * 0.44f

        // 1. Soft gravitational lensing radial aura
        haloPaint.shader = RadialGradient(
            centerX,
            centerY,
            haloRadius,
            intArrayOf(
                0x00FFFFFF,
                0x52FFFFFF,
                0x2AD8F3FF,
                0x0A93C5FD,
                0x00000000
            ),
            floatArrayOf(0.32f, 0.42f, 0.56f, 0.78f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(centerX, centerY, haloRadius, haloPaint)

        // 2. Rotating glowing white photon ring
        val photonSweep = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                0x28FFFFFF,
                0xE6FFFFFF.toInt(),
                0x66CBD5E1,
                0xFFFFFFFF.toInt(),
                0x28FFFFFF
            ),
            floatArrayOf(0f, 0.22f, 0.52f, 0.78f, 1f)
        )
        sweepMatrix.reset()
        sweepMatrix.setRotate(phaseDeg, centerX, centerY)
        photonSweep.setLocalMatrix(sweepMatrix)

        ringPaint.shader = photonSweep
        ringPaint.strokeWidth = (unit * 0.012f).coerceAtLeast(3f)
        canvas.drawCircle(centerX, centerY, horizonRadius * 1.12f, ringPaint)

        // 3. Tilted relativistic accretion disk arcs
        canvas.save()
        canvas.rotate(-18f, centerX, centerY)
        val diskRx = unit * 0.36f
        val diskRy = unit * 0.105f
        diskRect.set(centerX - diskRx, centerY - diskRy, centerX + diskRx, centerY + diskRy)

        val diskSweep = SweepGradient(
            centerX,
            centerY,
            intArrayOf(
                0x14FFFFFF,
                0xCCFFFFFF.toInt(),
                0x33E0F2FE,
                0xF2FFFFFF.toInt(),
                0x14FFFFFF
            ),
            floatArrayOf(0f, 0.28f, 0.54f, 0.82f, 1f)
        )
        sweepMatrix.reset()
        sweepMatrix.setRotate(phaseDeg * 1.35f, centerX, centerY)
        diskSweep.setLocalMatrix(sweepMatrix)
        ringPaint.shader = diskSweep
        ringPaint.strokeWidth = (unit * 0.016f).coerceAtLeast(4f)
        canvas.drawOval(diskRect, ringPaint)
        canvas.restore()

        // 4. Subtle orbiting micro-sparks
        for (i in 0 until 18) {
            val angle = Math.toRadians((phaseDeg * 0.85 + i * 20.0))
            val dist = horizonRadius * (1.35f + (i % 4) * 0.28f)
            val px = centerX + (cos(angle) * dist).toFloat()
            val py = centerY + (sin(angle) * dist * 0.62f).toFloat()
            val alpha = 70 + (i % 3) * 55
            particlePaint.color = Color.argb(alpha, 240, 248, 255)
            canvas.drawCircle(px, py, (unit * 0.0032f).coerceAtLeast(1.3f), particlePaint)
        }

        // 5. Pitch-black event horizon core cleanly drawn on top
        canvas.drawCircle(centerX, centerY, horizonRadius, corePaint)
    }
}
