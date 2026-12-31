package com.fluxwall.app.wallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.fluxwall.app.data.StudioConfig
import com.fluxwall.app.render.ClockRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Thread-confined OpenGL ES 2.0 renderer that composites ExoPlayer video frames (via SurfaceTexture)
 * beneath a crisp ClockRenderer ARGB overlay texture so Video + Clock never locks the same Surface.
 */
class GlVideoClockRenderer(
    private val windowSurface: Surface,
    initialWidth: Int,
    initialHeight: Int,
    private val onVideoSurfaceReady: (Surface) -> Unit,
    private val onFatalGlError: () -> Unit
) {

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var surfaceWidth = initialWidth.coerceAtLeast(1)
    private var surfaceHeight = initialHeight.coerceAtLeast(1)
    private var videoWidth = 0
    private var videoHeight = 0

    private var oesProgram = 0
    private var overlayProgram = 0
    private var oesTexId = 0
    private var overlayTexId = 0

    private var videoSurfaceTexture: SurfaceTexture? = null
    private var videoInputSurface: Surface? = null

    private val stMatrix = FloatArray(16)
    private val clockRenderer = ClockRenderer()
    private var overlayBitmap: Bitmap? = null
    private var overlayCanvas: Canvas? = null
    @Volatile
    private var overlayDirty = true
    @Volatile
    private var pendingConfig: StudioConfig? = null
    @Volatile
    private var pendingAnimProgress = 1f
    @Volatile
    private var pendingBattery = 85

    @Volatile
    private var released = false
    @Volatile
    private var frameAvailable = false

    private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(floatArrayOf(
            // X, Y, U, V
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )).apply { position(0) }

    private val croppedUvVertices: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    fun start(initialConfig: StudioConfig, batteryPercent: Int) {
        pendingConfig = initialConfig
        pendingBattery = batteryPercent
        val thread = HandlerThread("AuraWallGL").apply { start() }
        glThread = thread
        glHandler = Handler(thread.looper)
        glHandler?.post {
            if (!initGl()) {
                releaseInternal()
                onFatalGlError()
            }
        }
    }

    fun updateSize(width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        glHandler?.post {
            if (released) return@post
            surfaceWidth = width
            surfaceHeight = height
            GLES20.glViewport(0, 0, width, height)
            rebuildOverlayBitmap()
            rebuildCroppedQuad()
            overlayDirty = true
            drawFrameInternal()
        }
    }

    fun updateVideoSize(w: Int, h: Int) {
        if (released || w <= 0 || h <= 0) return
        glHandler?.post {
            if (released) return@post
            videoWidth = w
            videoHeight = h
            rebuildCroppedQuad()
        }
    }

    fun updateOverlay(config: StudioConfig, animProgress: Float = 1f, batteryPercent: Int = 85) {
        pendingConfig = config
        pendingAnimProgress = animProgress
        pendingBattery = batteryPercent
        overlayDirty = true
        glHandler?.post {
            if (!released) {
                drawFrameInternal()
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null
        if (handler != null && thread != null && thread.isAlive) {
            handler.post {
                releaseInternal()
                thread.quitSafely()
            }
        } else {
            runCatching { thread?.quitSafely() }
        }
    }

    private fun initGl(): Boolean {
        return try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0 || configs[0] == null
            ) return false

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], windowSurface, surfAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return false

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false

            oesProgram = buildProgram(VERTEX_SHADER, OES_FRAGMENT_SHADER)
            overlayProgram = buildProgram(VERTEX_SHADER, OVERLAY_FRAGMENT_SHADER)
            if (oesProgram == 0 || overlayProgram == 0) return false

            val texIds = IntArray(2)
            GLES20.glGenTextures(2, texIds, 0)
            oesTexId = texIds[0]
            overlayTexId = texIds[1]

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            android.opengl.Matrix.setIdentityM(stMatrix, 0)
            rebuildOverlayBitmap()
            rebuildCroppedQuad()

            val st = SurfaceTexture(oesTexId).apply {
                setOnFrameAvailableListener({
                    frameAvailable = true
                    glHandler?.post { if (!released) drawFrameInternal() }
                }, glHandler)
            }
            videoSurfaceTexture = st
            val vSurf = Surface(st)
            videoInputSurface = vSurf
            onVideoSurfaceReady(vSurf)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun drawFrameInternal() {
        if (released || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
        try {
            if (frameAvailable) {
                frameAvailable = false
                videoSurfaceTexture?.updateTexImage()
                videoSurfaceTexture?.getTransformMatrix(stMatrix)
            }

            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            // 1. Draw OES Video Quad (center-cropped)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glUseProgram(oesProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(oesProgram, "uTexture"), 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(oesProgram, "uTexMatrix"), 1, false, stMatrix, 0)
            drawQuad(oesProgram, croppedUvVertices)

            // 2. Upload Clock Overlay Bitmap if dirty and composite on top
            if (overlayDirty) {
                uploadOverlayBitmap()
                overlayDirty = false
            }

            val identity = floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, -1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 1f, 0f, 1f
            )
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(overlayProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(overlayProgram, "uTexture"), 1)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(overlayProgram, "uTexMatrix"), 1, false, identity, 0)
            drawQuad(overlayProgram, quadVertices)

            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        } catch (_: Exception) {
            // Protect GL render thread
        }
    }

    private fun drawQuad(program: Int, buffer: FloatBuffer) {
        val posHandle = GLES20.glGetAttribLocation(program, "aPosition")
        val texHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 16, buffer)
        buffer.position(2)
        GLES20.glEnableVertexAttribArray(texHandle)
        GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 16, buffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posHandle)
        GLES20.glDisableVertexAttribArray(texHandle)
    }

    private fun rebuildOverlayBitmap() {
        overlayBitmap?.let { if (!it.isRecycled) it.recycle() }
        val w = surfaceWidth.coerceIn(1, 1440)
        val h = surfaceHeight.coerceIn(1, 3200)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        overlayBitmap = bmp
        overlayCanvas = Canvas(bmp)
    }

    private fun uploadOverlayBitmap() {
        val bmp = overlayBitmap ?: return
        val canvas = overlayCanvas ?: return
        val cfg = pendingConfig ?: return
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        clockRenderer.draw(
            canvas = canvas,
            width = bmp.width,
            height = bmp.height,
            config = cfg,
            animProgress = pendingAnimProgress,
            batteryPercent = pendingBattery
        )
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexId)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
    }

    private fun rebuildCroppedQuad() {
        var uMin = 0f
        var uMax = 1f
        var vMin = 0f
        var vMax = 1f
        if (videoWidth > 0 && videoHeight > 0 && surfaceWidth > 0 && surfaceHeight > 0) {
            val scaleX = surfaceWidth.toFloat() / videoWidth.toFloat()
            val scaleY = surfaceHeight.toFloat() / videoHeight.toFloat()
            val targetScale = max(scaleX, scaleY)
            val uSpan = (surfaceWidth / (videoWidth * targetScale)).coerceIn(0f, 1f)
            val vSpan = (surfaceHeight / (videoHeight * targetScale)).coerceIn(0f, 1f)
            uMin = (1f - uSpan) * 0.5f
            uMax = 1f - uMin
            vMin = (1f - vSpan) * 0.5f
            vMax = 1f - vMin
        }
        croppedUvVertices.clear()
        croppedUvVertices.put(floatArrayOf(
            -1f, -1f, uMin, vMin,
             1f, -1f, uMax, vMin,
            -1f,  1f, uMin, vMax,
             1f,  1f, uMax, vMax
        ))
        croppedUvVertices.position(0)
    }

    private fun buildProgram(vertexSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        if (vs == 0 || fs == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun releaseInternal() {
        runCatching { videoInputSurface?.release() }
        videoInputSurface = null
        runCatching { videoSurfaceTexture?.release() }
        videoSurfaceTexture = null

        overlayBitmap?.let { if (!it.isRecycled) it.recycle() }
        overlayBitmap = null
        overlayCanvas = null

        if (oesProgram != 0) runCatching { GLES20.glDeleteProgram(oesProgram) }
        if (overlayProgram != 0) runCatching { GLES20.glDeleteProgram(overlayProgram) }
        oesProgram = 0
        overlayProgram = 0

        if (oesTexId != 0 || overlayTexId != 0) {
            runCatching { GLES20.glDeleteTextures(2, intArrayOf(oesTexId, overlayTexId), 0) }
            oesTexId = 0
            overlayTexId = 0
        }

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                eglSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            runCatching { EGL14.eglTerminate(eglDisplay) }
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """

        private const val OES_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        private const val OVERLAY_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
