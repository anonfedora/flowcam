package app.flowcam.gl

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GPU path used only for **portrait (9:16)** output and center-cropping.
 *
 * Camera -> SurfaceTexture (OES texture) -> one textured quad rotated 90° -> encoder input Surface
 * (+ optional preview Surface). Still zero-copy: pixels never leave the GPU, and the camera's
 * sensor timestamp is forwarded with eglPresentationTimeANDROID so A/V sync is unchanged.
 *
 * Landscape streaming does NOT use this class: the camera writes straight into the encoder.
 */
class GlRotator(
    private val encoderSurface: Surface,
    private val outWidth: Int,
    private val outHeight: Int,
    private val camWidth: Int,
    private val camHeight: Int,
    private val rotationDeg: Int,
    private val mirror: Boolean,
) {
    private val thread = HandlerThread("flowcam-gl").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var encEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewSize = 0 to 0

    /** The preview's current crop scale (sx, sy as actually applied, mirror sign included) — read
     * by StreamPipeline to invert a tap position back to sensor-native coordinates for
     * tap-to-focus. Written only from the GL thread (in computeScale), read from the pipeline
     * thread; a torn read of a Pair<Float,Float> box reference can only ever yield a value that
     * was validly written by one of the two assignments, never a mix of their fields. */
    @Volatile var previewScale: Pair<Float, Float> = 1f to 1f
        private set

    private var program = 0
    private var tex = 0
    private lateinit var surfaceTexture: SurfaceTexture
    lateinit var cameraSurface: Surface
        private set

    private val stMatrix = FloatArray(16)
    private val encMvp = FloatArray(16)
    private val previewMvp = FloatArray(16)

    // Screen positions are always the plain full-screen square; only which texture corner (u,v)
    // lands at which screen corner (BL/BR/TL/TR) encodes the rotation. This replaced a parametric
    // Matrix.rotateM approach that was wrong twice in a row (see StreamPipeline/git history) —
    // getting the GL rotation-matrix convention, NDC y-direction, and SurfaceTexture's own
    // transform all consistent on paper turned out to be unfalsifiable without hardware, and
    // still came out wrong on a real device. A direct uv-corner lookup has no sign/axis/order
    // ambiguity to get backwards: it's either visibly the right corner or visibly not.
    private fun quadFor(rotationDeg: Int): FloatBuffer {
        // (u,v) assigned to each screen corner: BL, BR, TL, TR.
        val uv = when (((rotationDeg % 360) + 360) % 360) {
            90 -> floatArrayOf(1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f)
            180 -> floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f)
            270 -> floatArrayOf(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)
            else -> floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        }
        val pos = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val data = FloatArray(16)
        for (i in 0 until 4) {
            data[i * 4] = pos[i * 2]; data[i * 4 + 1] = pos[i * 2 + 1]
            data[i * 4 + 2] = uv[i * 2]; data[i * 4 + 3] = uv[i * 2 + 1]
        }
        return ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }
    }

    private val quad: FloatBuffer = quadFor(rotationDeg)

    /** Blocks until the GL thread is ready; returns the Surface the camera must render into. */
    fun start(): Surface {
        val lock = Object()
        var ready = false
        handler.post {
            initEgl()
            initGl()
            synchronized(lock) { ready = true; lock.notifyAll() }
        }
        synchronized(lock) { while (!ready) lock.wait() }
        return cameraSurface
    }

    fun setPreview(surface: Surface?, width: Int, height: Int) = handler.post {
        if (previewEgl != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, previewEgl); previewEgl = EGL14.EGL_NO_SURFACE
        }
        if (surface != null && surface.isValid) {
            previewEgl = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            previewSize = width to height
            // The preview box can be a completely different shape than the encoder's output
            // (e.g. toggling fullscreen resizes the on-screen SurfaceView to the phone's full
            // display aspect, nothing like 16:9 or 9:16) — recompute its own crop scale rather
            // than reusing the encoder's, which is what made fullscreen stretch worse, not better.
            previewScale = computeScale(previewMvp, width, height)
        }
    }

    private fun initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1, // required for MediaCodec input surfaces
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0)
        config = configs[0]
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        encEgl = EGL14.eglCreateWindowSurface(display, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
    }

    private fun initGl() {
        program = buildProgram(VERTEX, FRAGMENT)
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        surfaceTexture = SurfaceTexture(tex).apply {
            setDefaultBufferSize(camWidth, camHeight)
            setOnFrameAvailableListener({ drawFrame() }, handler)
        }
        cameraSurface = Surface(surfaceTexture)

        computeScale(encMvp, outWidth, outHeight)
        // No preview attached yet at this point (set later via setPreview, which computes its
        // own previewMvp) — seed it the same as the encoder's so there's a sane matrix in case
        // draw() ever runs before the first setPreview call.
        previewScale = computeScale(previewMvp, outWidth, outHeight)
    }

    /** Scale only, so the (already-rotated-via-uv-table) camera image *covers* a destination of
     * size (dstW, dstH) — center crop. The rotation itself goes through the uv table, not this
     * matrix. Each output surface gets its own matrix: the encoder and the on-screen preview can
     * be (and, across fullscreen toggles, often are) completely different shapes. Returns the
     * (sx, sy) actually applied, so callers needing to invert the crop (tap-to-focus) can. */
    private fun computeScale(out: FloatArray, dstW: Int, dstH: Int): Pair<Float, Float> {
        Matrix.setIdentityM(out, 0)
        val rotated = rotationDeg % 180 != 0
        val srcAspect = if (rotated) camHeight.toFloat() / camWidth else camWidth.toFloat() / camHeight
        val dstAspect = dstW.toFloat() / dstH
        val (sx, sy) = if (srcAspect > dstAspect) (srcAspect / dstAspect) to 1f else 1f to (dstAspect / srcAspect)
        val signedSx = if (mirror) -sx else sx
        Matrix.scaleM(out, 0, signedSx, sy, 1f)
        return signedSx to sy
    }

    private fun drawFrame() {
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(stMatrix)
        val ts = surfaceTexture.timestamp

        EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
        draw(outWidth, outHeight, encMvp)
        EGLExt.eglPresentationTimeANDROID(display, encEgl, ts) // keep the camera sensor timestamp
        EGL14.eglSwapBuffers(display, encEgl)

        if (previewEgl != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, previewEgl, previewEgl, context)
            draw(previewSize.first, previewSize.second, previewMvp)
            EGL14.eglSwapBuffers(display, previewEgl)
        }
    }

    private fun draw(w: Int, h: Int, mvp: FloatArray) {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(program)
        val aPos = GLES20.glGetAttribLocation(program, "aPos")
        val aUv = GLES20.glGetAttribLocation(program, "aUv")
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aUv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uSt"), 1, false, stMatrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        handler.post {
            runCatching { surfaceTexture.release() }
            runCatching { cameraSurface.release() }
            if (previewEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, previewEgl)
            if (encEgl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, encEgl)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        thread.quitSafely()
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(it)
        }
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val VERTEX = """
            attribute vec4 aPos;
            attribute vec4 aUv;
            uniform mat4 uMvp;
            uniform mat4 uSt;
            varying vec2 vUv;
            void main() {
                gl_Position = uMvp * aPos;
                vUv = (uSt * aUv).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vUv); }
        """
    }
}
