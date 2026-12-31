package com.vrcinema.player

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * OpenGL ES 2.0 dual-eye VR cinema renderer.
 *
 * Pass 1: Renders a normal 2D video onto a flat or curved IMAX virtual screen in an offscreen FBO.
 * Pass 2: Applies optional Cardboard-style radial barrel distortion for each eye viewport.
 */
class VrCinemaRenderer(
    private val headTracker: HeadTracker,
    private val onSurfaceReady: (SurfaceTexture) -> Unit,
    private val onViewportChanged: (Int, Int) -> Unit = { _, _ -> }
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    @Volatile
    var settings: VrSettings = VrSettings()

    @Volatile
    private var videoAspect: Float = 16f / 9f

    @Volatile
    private var fboReady = false

    @Volatile
    private var frameAvailable = false

    private var surfaceWidth = 1
    private var surfaceHeight = 1
    private var maxTextureSize = 4096

    // External video texture
    private var oesTextureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val texMatrix = FloatArray(16)

    // Offscreen FBO for Pass 1 -> Pass 2 lens distortion
    private var fboId = 0
    private var fboTextureId = 0
    private var fboDepthId = 0
    private var fboWidth = 0
    private var fboHeight = 0

    // Shader programs
    private var screenProgram = 0
    private var sPositionHandle = 0
    private var sTexCoordHandle = 0
    private var sMvpHandle = 0
    private var sTexMatrixHandle = 0
    private var sTextureHandle = 0

    private var warpProgram = 0
    private var wPositionHandle = 0
    private var wTexCoordHandle = 0
    private var wTextureHandle = 0
    private var wDistortionHandle = 0
    private var wCenterShiftHandle = 0

    // Virtual screen geometry (rebuilt when curve or aspect changes)
    private var vertexBuffer: FloatBuffer? = null
    private var texCoordBuffer: FloatBuffer? = null
    private var indexBuffer: ShortBuffer? = null
    private var indexCount = 0
    private var builtCurved: Boolean? = null
    private var builtAspect: Float = -1f

    // Fullscreen quad for distortion pass
    private val quadVertices = floatArrayOf(
        -1f, -1f,
         1f, -1f,
        -1f,  1f,
         1f,  1f
    )
    private val quadTexCoords = floatArrayOf(
        0f, 0f,
        1f, 0f,
        0f, 1f,
        1f, 1f
    )
    private val quadVertexBuffer: FloatBuffer = floatArrayToBuffer(quadVertices)
    private val quadTexCoordBuffer: FloatBuffer = floatArrayToBuffer(quadTexCoords)

    // Matrices (pre-allocated to avoid per-frame GC stalls during 4K playback)
    private val projectionMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val headMatrix = FloatArray(16)
    private val combinedView = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        synchronized(this) {
            frameAvailable = true
        }
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            videoAspect = (width.toFloat() / height.toFloat()).coerceIn(0.4f, 3.5f)
            // Keep full 4K clarity while safely clamping only if a video exceeds GPU max texture size
            val safeMax = maxTextureSize.coerceAtLeast(1920)
            var bufW = width
            var bufH = height
            if (bufW > safeMax || bufH > safeMax) {
                val scale = minOf(safeMax.toFloat() / bufW, safeMax.toFloat() / bufH)
                bufW = (bufW * scale).toInt().coerceAtLeast(64)
                bufH = (bufH * scale).toInt().coerceAtLeast(64)
            }
            surfaceTexture?.setDefaultBufferSize(bufW, bufH)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        val maxTexBuf = IntArray(1)
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexBuf, 0)
        if (maxTexBuf[0] > 0) {
            maxTextureSize = maxTexBuf[0]
        }

        Matrix.setIdentityM(texMatrix, 0)
        Matrix.setIdentityM(headMatrix, 0)

        screenProgram = createProgram(SCREEN_VERTEX_SHADER, SCREEN_FRAGMENT_SHADER)
        sPositionHandle = GLES20.glGetAttribLocation(screenProgram, "aPosition")
        sTexCoordHandle = GLES20.glGetAttribLocation(screenProgram, "aTexCoord")
        sMvpHandle = GLES20.glGetUniformLocation(screenProgram, "uMvpMatrix")
        sTexMatrixHandle = GLES20.glGetUniformLocation(screenProgram, "uTexMatrix")
        sTextureHandle = GLES20.glGetUniformLocation(screenProgram, "sTexture")

        warpProgram = createProgram(WARP_VERTEX_SHADER, WARP_FRAGMENT_SHADER)
        wPositionHandle = GLES20.glGetAttribLocation(warpProgram, "aPosition")
        wTexCoordHandle = GLES20.glGetAttribLocation(warpProgram, "aTexCoord")
        wTextureHandle = GLES20.glGetUniformLocation(warpProgram, "sTexture")
        wDistortionHandle = GLES20.glGetUniformLocation(warpProgram, "uDistortion")
        wCenterShiftHandle = GLES20.glGetUniformLocation(warpProgram, "uCenterShift")

        oesTextureId = createOesTexture()
        val st = SurfaceTexture(oesTextureId)
        st.setDefaultBufferSize(1920, 1080)
        st.setOnFrameAvailableListener(this)
        surfaceTexture = st

        rebuildScreenMeshIfNeeded(settings.curvedScreen, videoAspect)
        onSurfaceReady(st)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        ensureFbo(surfaceWidth / 2, surfaceHeight)
        onViewportChanged(surfaceWidth, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture
        val shouldUpdate = synchronized(this) {
            if (frameAvailable) {
                frameAvailable = false
                true
            } else {
                false
            }
        }
        if (st != null && shouldUpdate) {
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
            } catch (_: Exception) {
                // Ignore transient SurfaceTexture race during teardown
            }
        }

        val current = settings
        rebuildScreenMeshIfNeeded(current.curvedScreen, videoAspect)

        if (current.vrMode) {
            val eyeW = (surfaceWidth / 2).coerceAtLeast(1)
            val eyeH = surfaceHeight.coerceAtLeast(1)
            ensureFbo(eyeW, eyeH)

            // Draw both eyes: left = -1, right = +1
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            renderEye(
                viewportX = 0,
                viewportW = eyeW,
                viewportH = eyeH,
                eyeSide = -1f,
                current = current
            )
            renderEye(
                viewportX = eyeW,
                viewportW = surfaceWidth - eyeW,
                viewportH = eyeH,
                eyeSide = 1f,
                current = current
            )
        } else {
            // Normal 2D preview mode (full screen, no lens warp)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            drawVirtualScreen(
                width = surfaceWidth,
                height = surfaceHeight,
                eyeShiftX = 0f,
                current = current
            )
        }
    }

    private fun renderEye(
        viewportX: Int,
        viewportW: Int,
        viewportH: Int,
        eyeSide: Float,
        current: VrSettings
    ) {
        // Automatic eye-focus (convergence) adjustment as screen size grows or shrinks:
        // On modern ~6.7" phones, the two screen-half centers sit ~77mm apart while human/lens IPD
        // is ~63mm, so bake in a gentle inward baseline (+0.085) so 0% IPD aligns naturally.
        val autoFocus = (1.0f / sqrt(current.screenSize.coerceIn(0.5f, 2.0f))).coerceIn(0.68f, 1.35f)
        val inwardPerEye = (0.085f - current.ipdOffset * 0.45f) * autoFocus
        // Negative camera X for left eye moves the virtual screen RIGHT (inward toward the nose bridge),
        // matching center.x = 0.5 + inwardPerEye in the warp shader so both shifts reinforce cleanly.
        val eyeShift = eyeSide * inwardPerEye * 0.55f
        val warpCenterShift = -eyeSide * inwardPerEye

        // Pass 1: Render virtual cinema screen into offscreen FBO (only if FBO is complete)
        if (!fboReady) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(viewportX, 0, viewportW, viewportH)
            drawVirtualScreen(
                width = viewportW,
                height = viewportH,
                eyeShiftX = eyeShift,
                current = current
            )
            return
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glViewport(0, 0, fboWidth, fboHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        drawVirtualScreen(
            width = fboWidth,
            height = fboHeight,
            eyeShiftX = eyeShift,
            current = current
        )

        // Pass 2: Apply barrel distortion for VR headset lenses onto the screen viewport
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(viewportX, 0, viewportW, viewportH)

        GLES20.glUseProgram(warpProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId)
        GLES20.glUniform1i(wTextureHandle, 0)
        GLES20.glUniform1f(wDistortionHandle, current.distortion)
        GLES20.glUniform1f(wCenterShiftHandle, warpCenterShift)

        quadVertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(wPositionHandle)
        GLES20.glVertexAttribPointer(wPositionHandle, 2, GLES20.GL_FLOAT, false, 0, quadVertexBuffer)

        quadTexCoordBuffer.position(0)
        GLES20.glEnableVertexAttribArray(wTexCoordHandle)
        GLES20.glVertexAttribPointer(wTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, quadTexCoordBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(wPositionHandle)
        GLES20.glDisableVertexAttribArray(wTexCoordHandle)
    }

    private fun drawVirtualScreen(
        width: Int,
        height: Int,
        eyeShiftX: Float,
        current: VrSettings
    ) {
        val vBuf = vertexBuffer ?: return
        val tBuf = texCoordBuffer ?: return
        val iBuf = indexBuffer ?: return

        val aspect = width.toFloat() / height.toFloat().coerceAtLeast(1f)
        val fovY = 68f
        Matrix.perspectiveM(projectionMatrix, 0, fovY, aspect, 0.1f, 30f)

        // Camera slightly shifted for eye IPD
        Matrix.setLookAtM(
            viewMatrix, 0,
            eyeShiftX, 0f, 0f,
            eyeShiftX, 0f, -1f,
            0f, 1f, 0f
        )

        if (current.headTracking && headTracker.isSensorAvailable) {
            headTracker.getRelativeViewMatrix(headMatrix)
        } else {
            Matrix.setIdentityM(headMatrix, 0)
        }

        // Auto-focus distance keeps angular comfort natural as screen size changes
        val baseDist = 2.7f
        val autoFocusDist = baseDist + (current.screenSize - 1.15f) * 0.70f
        val screenZ = -autoFocusDist.coerceIn(2.2f, 3.7f)

        // Apply head rotation around the viewer first, then stereo eye offset relative to the head
        Matrix.multiplyMM(combinedView, 0, viewMatrix, 0, headMatrix, 0)

        // Place virtual screen at the auto-focus cinema distance; scale X/Y around center
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, 0f, screenZ)
        Matrix.scaleM(modelMatrix, 0, current.screenSize, current.screenSize, 1.0f)

        Matrix.multiplyMM(mvMatrix, 0, combinedView, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

        GLES20.glUseProgram(screenProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(sTextureHandle, 0)
        GLES20.glUniformMatrix4fv(sMvpHandle, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(sTexMatrixHandle, 1, false, texMatrix, 0)

        vBuf.position(0)
        GLES20.glEnableVertexAttribArray(sPositionHandle)
        GLES20.glVertexAttribPointer(sPositionHandle, 3, GLES20.GL_FLOAT, false, 0, vBuf)

        tBuf.position(0)
        GLES20.glEnableVertexAttribArray(sTexCoordHandle)
        GLES20.glVertexAttribPointer(sTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, tBuf)

        iBuf.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, iBuf)

        GLES20.glDisableVertexAttribArray(sPositionHandle)
        GLES20.glDisableVertexAttribArray(sTexCoordHandle)
    }

    private fun rebuildScreenMeshIfNeeded(curved: Boolean, aspect: Float) {
        if (builtCurved == curved && kotlin.math.abs(builtAspect - aspect) < 0.01f) return
        builtCurved = curved
        builtAspect = aspect

        val cols = 32
        val rows = 16
        val baseHeight = 2.40f
        val baseWidth = baseHeight * aspect

        val vertices = FloatArray((cols + 1) * (rows + 1) * 3)
        val texCoords = FloatArray((cols + 1) * (rows + 1) * 2)
        val indices = ShortArray(cols * rows * 6)

        val arcAngleRad = if (curved) (58.0 * PI / 180.0).toFloat() else 0f
        val radius = if (curved && arcAngleRad > 0f) baseWidth / arcAngleRad else 1f

        var vi = 0
        var ti = 0
        for (r in 0..rows) {
            val v = r.toFloat() / rows.toFloat()
            val y = (v - 0.5f) * baseHeight
            for (c in 0..cols) {
                val u = c.toFloat() / cols.toFloat()
                val x: Float
                val z: Float
                if (curved) {
                    val angle = (u - 0.5f) * arcAngleRad
                    x = radius * sin(angle)
                    z = radius * (1f - cos(angle))
                } else {
                    x = (u - 0.5f) * baseWidth
                    z = 0f
                }
                vertices[vi++] = x
                vertices[vi++] = y
                vertices[vi++] = z

                texCoords[ti++] = u
                texCoords[ti++] = v
            }
        }

        var ii = 0
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val p0 = (r * (cols + 1) + c).toShort()
                val p1 = (p0 + 1).toShort()
                val p2 = ((r + 1) * (cols + 1) + c).toShort()
                val p3 = (p2 + 1).toShort()

                indices[ii++] = p0
                indices[ii++] = p1
                indices[ii++] = p2

                indices[ii++] = p1
                indices[ii++] = p3
                indices[ii++] = p2
            }
        }

        vertexBuffer = floatArrayToBuffer(vertices)
        texCoordBuffer = floatArrayToBuffer(texCoords)
        indexBuffer = shortArrayToBuffer(indices)
        indexCount = indices.size
    }

    private fun ensureFbo(width: Int, height: Int) {
        val w = width.coerceAtLeast(64)
        val h = height.coerceAtLeast(64)
        if (fboId != 0 && fboWidth == w && fboHeight == h) return

        deleteFbo()
        fboWidth = w
        fboHeight = h

        val fbos = IntArray(1)
        GLES20.glGenFramebuffers(1, fbos, 0)
        fboId = fbos[0]

        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        fboTextureId = textures[0]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
            fboWidth, fboHeight, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val renderBuffers = IntArray(1)
        GLES20.glGenRenderbuffers(1, renderBuffers, 0)
        fboDepthId = renderBuffers[0]
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, fboDepthId)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, fboWidth, fboHeight)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, fboTextureId, 0
        )
        GLES20.glFramebufferRenderbuffer(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT,
            GLES20.GL_RENDERBUFFER, fboDepthId
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        fboReady = (status == GLES20.GL_FRAMEBUFFER_COMPLETE)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun deleteFbo() {
        fboReady = false
        if (fboId != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        if (fboTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(fboTextureId), 0)
            fboTextureId = 0
        }
        if (fboDepthId != 0) {
            GLES20.glDeleteRenderbuffers(1, intArrayOf(fboDepthId), 0)
            fboDepthId = 0
        }
    }

    /**
     * Must be called on the GL thread (via GLSurfaceView.queueEvent) to free GPU resources.
     */
    fun release() {
        deleteFbo()
        try {
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
        } catch (_: Exception) {
        }
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (screenProgram != 0) {
            GLES20.glDeleteProgram(screenProgram)
            screenProgram = 0
        }
        if (warpProgram != 0) {
            GLES20.glDeleteProgram(warpProgram)
            warpProgram = 0
        }
    }

    private fun createOesTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val id = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw RuntimeException("GL program link failed: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("GL shader compile failed: $log")
        }
        return shader
    }

    private fun floatArrayToBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    private fun shortArrayToBuffer(data: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(data.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(data)
                position(0)
            }

    companion object {
        private const val SCREEN_VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val SCREEN_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """

        private const val WARP_VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """

        private const val WARP_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D sTexture;
            uniform float uDistortion;
            uniform float uCenterShift;
            void main() {
                vec2 center = vec2(0.5 + uCenterShift, 0.5);
                vec2 p = (vTexCoord - center) * 2.0;
                float r2 = dot(p, p);
                float k1 = uDistortion * 0.55;
                float k2 = uDistortion * 0.25;
                float scale = 1.0 + k1 * r2 + k2 * r2 * r2;
                vec2 warped = p * scale;
                vec2 uv = warped * 0.5 + vec2(0.5, 0.5);
                if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                } else {
                    gl_FragColor = texture2D(sTexture, uv);
                }
            }
        """
    }
}
