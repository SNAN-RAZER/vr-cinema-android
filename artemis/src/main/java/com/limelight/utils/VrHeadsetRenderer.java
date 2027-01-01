package com.limelight.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.os.Build;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Low-latency OpenGL ES 2.0 dual-eye VR Headset renderer for embedded Artemis streams.
 *
 * Splits any normal 2D Apollo / Sunshine PC game or desktop stream side-by-side (Left | Right)
 * with curved IMAX or flat virtual screen, auto eye-focus convergence, Cardboard-style barrel
 * lens distortion, OLED black surround, optional center divider, and verified row-major
 * quaternion head tracking. Automatically shares calibration settings from "vr_cinema_prefs".
 */
public class VrHeadsetRenderer implements GLSurfaceView.Renderer,
        SurfaceTexture.OnFrameAvailableListener,
        SensorEventListener {

    private static final String PREFS_NAME = "vr_cinema_prefs";

    private final Context context;
    private final Stereo3DRenderer.OnSurfaceReadyListener onSurfaceReadyListener;
    private final SharedPreferences vrPrefs;
    private final SensorManager sensorManager;
    private final WindowManager windowManager;
    private final Sensor rotationSensor;

    // Video texture state
    private int oesTextureId = 0;
    private SurfaceTexture surfaceTexture;
    private Surface videoSurface;
    private final float[] texMatrix = new float[16];
    private final Object frameLock = new Object();
    private volatile boolean frameAvailable = false;

    // Viewport / FBO state
    private int surfaceWidth = 1;
    private int surfaceHeight = 1;
    private int maxTextureSize = 4096;
    private volatile int initialVideoWidth = 1920;
    private volatile int initialVideoHeight = 1080;
    private volatile float videoAspect = 16f / 9f;
    private int fboId = 0;
    private int fboTextureId = 0;
    private int fboDepthId = 0;
    private int fboWidth = 0;
    private int fboHeight = 0;
    private boolean fboReady = false;

    // Shaders
    private int screenProgram = 0;
    private int sPositionHandle = 0;
    private int sTexCoordHandle = 0;
    private int sMvpHandle = 0;
    private int sTexMatrixHandle = 0;
    private int sTextureHandle = 0;

    private int warpProgram = 0;
    private int wPositionHandle = 0;
    private int wTexCoordHandle = 0;
    private int wTextureHandle = 0;
    private int wDistortionHandle = 0;
    private int wCenterShiftHandle = 0;

    private int dividerProgram = 0;
    private int dPositionHandle = 0;
    private int dColorHandle = 0;

    // Screen mesh
    private FloatBuffer vertexBuffer;
    private FloatBuffer texCoordBuffer;
    private ShortBuffer indexBuffer;
    private int indexCount = 0;
    private Boolean builtCurved = null;
    private float builtAspect = -1f;

    // Fullscreen quad & center divider line
    private final FloatBuffer quadVertexBuffer = floatBuffer(new float[]{-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});
    private final FloatBuffer quadTexCoordBuffer = floatBuffer(new float[]{0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f});
    private final FloatBuffer dividerVertexBuffer = floatBuffer(new float[]{0f, -1f, 0f, 1f});

    // Pre-allocated matrices (zero per-frame GC allocation)
    private final float[] projectionMatrix = new float[16];
    private final float[] viewMatrix = new float[16];
    private final float[] headMatrix = new float[16];
    private final float[] combinedView = new float[16];
    private final float[] modelMatrix = new float[16];
    private final float[] mvMatrix = new float[16];
    private final float[] mvpMatrix = new float[16];

    // VR Settings (reloaded smoothly from vr_cinema_prefs)
    private volatile boolean curvedScreen = true;
    private volatile boolean headTracking = true;
    private volatile boolean showDivider = true;
    private volatile float screenSize = 1.00f;
    private volatile float screenZoom = 1.00f;
    private volatile float ipdOffset = 0.0f;
    private volatile float distortion = 0.15f;
    private volatile float gyroSensitivity = 1.0f;
    private volatile boolean invertYaw = false;
    private volatile boolean invertPitch = false;
    private volatile float biasYaw = 0f;
    private volatile float biasPitch = 0f;
    private volatile float biasRoll = 0f;
    private volatile int vrRenderQuality = 1; // 0=Standard 1.0x, 1=High 1.25x, 2=Match Stream (up to 1440p)
    private long lastPrefsReloadMs = 0L;

    // Quaternion head-tracking state (row-major matrix -> unit quaternion)
    private final Object sensorLock = new Object();
    private final float[] rawMatrix = new float[16];
    private final float[] remappedMatrix = new float[16];
    private float[] refQ = new float[]{1f, 0f, 0f, 0f};
    private float[] currentQ = new float[]{1f, 0f, 0f, 0f};
    private float[] smoothedQ = new float[]{1f, 0f, 0f, 0f};
    private boolean hasReference = false;
    private boolean hasSample = false;
    private int lastDisplayRotation = -1;
    private int settlingSamples = 0;
    private long lastSampleNs = 0L;
    private long sessionStartNs = 0L;
    private boolean sensorStarted = false;

    public VrHeadsetRenderer(Context context, Stereo3DRenderer.OnSurfaceReadyListener listener) {
        this.context = context;
        this.onSurfaceReadyListener = listener;
        this.vrPrefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.sensorManager = (SensorManager) this.context.getSystemService(Context.SENSOR_SERVICE);
        this.windowManager = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
        Sensor s = null;
        if (sensorManager != null) {
            s = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (s == null) {
                s = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            }
        }
        this.rotationSensor = s;

        Matrix.setIdentityM(texMatrix, 0);
        Matrix.setIdentityM(headMatrix, 0);
        Matrix.setIdentityM(rawMatrix, 0);
        Matrix.setIdentityM(remappedMatrix, 0);
        reloadSettings();
        startSensor();
    }

    public void reloadSettings() {
        curvedScreen = vrPrefs.getBoolean("curved_screen", true);
        headTracking = vrPrefs.getBoolean("head_tracking", true);
        showDivider = vrPrefs.getBoolean("show_divider", true);
        screenSize = clamp(vrPrefs.getFloat("screen_size", 1.00f), 0.5f, 2.0f);
        screenZoom = clamp(vrPrefs.getFloat("screen_zoom", 1.00f), 0.5f, 2.0f);
        ipdOffset = clamp(vrPrefs.getFloat("ipd_offset", 0.0f), -0.25f, 0.25f);
        distortion = clamp(vrPrefs.getFloat("distortion", 0.15f), 0.0f, 0.60f);
        gyroSensitivity = clamp(vrPrefs.getFloat("gyro_sensitivity", 1.0f), 0.5f, 1.5f);
        invertYaw = vrPrefs.getBoolean("invert_yaw", false);
        invertPitch = vrPrefs.getBoolean("invert_pitch", false);
        biasYaw = vrPrefs.getFloat("gyro_bias_yaw", 0f);
        biasPitch = vrPrefs.getFloat("gyro_bias_pitch", 0f);
        biasRoll = vrPrefs.getFloat("gyro_bias_roll", 0f);
        vrRenderQuality = Math.max(0, Math.min(2, vrPrefs.getInt("vr_render_quality", 1)));
    }

    public void setVideoAspect(float aspect) {
        if (aspect > 0.3f && aspect < 4.5f) {
            videoAspect = aspect;
        }
    }

    public void setVideoSize(int width, int height) {
        if (width > 0 && height > 0) {
            initialVideoWidth = width;
            initialVideoHeight = height;
            videoAspect = clamp((float) width / (float) height, 0.5f, 3.5f);
            int safeMax = Math.max(maxTextureSize, 1920);
            int bufW = width;
            int bufH = height;
            if (bufW > safeMax || bufH > safeMax) {
                float scale = Math.min((float) safeMax / bufW, (float) safeMax / bufH);
                bufW = Math.max(64, (int) (bufW * scale));
                bufH = Math.max(64, (int) (bufH * scale));
            }
            if (surfaceTexture != null) {
                surfaceTexture.setDefaultBufferSize(bufW, bufH);
            }
        }
    }

    public void recenter() {
        synchronized (sensorLock) {
            if (hasSample) {
                refQ = quatConjugate(currentQ);
                smoothedQ = new float[]{1f, 0f, 0f, 0f};
                sessionStartNs = lastSampleNs;
                hasReference = true;
            } else {
                hasReference = false;
            }
        }
    }

    public void startSensor() {
        if (rotationSensor == null || sensorManager == null || sensorStarted) return;
        sensorStarted = true;
        synchronized (sensorLock) {
            hasReference = false;
            hasSample = false;
            lastDisplayRotation = -1;
            settlingSamples = 0;
            lastSampleNs = 0L;
            sessionStartNs = 0L;
        }
        sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME);
    }

    public void stopSensor() {
        if (!sensorStarted || sensorManager == null) return;
        sensorStarted = false;
        sensorManager.unregisterListener(this);
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        synchronized (frameLock) {
            frameAvailable = true;
        }
    }

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);

        int[] maxTex = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0);
        if (maxTex[0] > 0) maxTextureSize = maxTex[0];

        screenProgram = createProgram(SCREEN_VERTEX_SHADER, SCREEN_FRAGMENT_SHADER);
        sPositionHandle = GLES20.glGetAttribLocation(screenProgram, "aPosition");
        sTexCoordHandle = GLES20.glGetAttribLocation(screenProgram, "aTexCoord");
        sMvpHandle = GLES20.glGetUniformLocation(screenProgram, "uMvpMatrix");
        sTexMatrixHandle = GLES20.glGetUniformLocation(screenProgram, "uTexMatrix");
        sTextureHandle = GLES20.glGetUniformLocation(screenProgram, "sTexture");

        warpProgram = createProgram(WARP_VERTEX_SHADER, WARP_FRAGMENT_SHADER);
        wPositionHandle = GLES20.glGetAttribLocation(warpProgram, "aPosition");
        wTexCoordHandle = GLES20.glGetAttribLocation(warpProgram, "aTexCoord");
        wTextureHandle = GLES20.glGetUniformLocation(warpProgram, "sTexture");
        wDistortionHandle = GLES20.glGetUniformLocation(warpProgram, "uDistortion");
        wCenterShiftHandle = GLES20.glGetUniformLocation(warpProgram, "uCenterShift");

        dividerProgram = createProgram(DIVIDER_VERTEX_SHADER, DIVIDER_FRAGMENT_SHADER);
        dPositionHandle = GLES20.glGetAttribLocation(dividerProgram, "aPosition");
        dColorHandle = GLES20.glGetUniformLocation(dividerProgram, "uColor");

        oesTextureId = createOesTexture();
        surfaceTexture = new SurfaceTexture(oesTextureId);
        int safeMax = Math.max(maxTextureSize, 1920);
        int bufW = Math.max(64, initialVideoWidth);
        int bufH = Math.max(64, initialVideoHeight);
        if (bufW > safeMax || bufH > safeMax) {
            float scale = Math.min((float) safeMax / bufW, (float) safeMax / bufH);
            bufW = Math.max(64, (int) (bufW * scale));
            bufH = Math.max(64, (int) (bufH * scale));
        }
        surfaceTexture.setDefaultBufferSize(bufW, bufH);
        surfaceTexture.setOnFrameAvailableListener(this);
        videoSurface = new Surface(surfaceTexture);

        rebuildMeshIfNeeded(curvedScreen, videoAspect);
        if (onSurfaceReadyListener != null) {
            onSurfaceReadyListener.onStereo3DSurfaceReady(videoSurface);
        }
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        surfaceWidth = Math.max(1, width);
        surfaceHeight = Math.max(1, height);
        ensureFbo(surfaceWidth / 2, surfaceHeight);
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastPrefsReloadMs > 1500L) {
            lastPrefsReloadMs = nowMs;
            reloadSettings();
        }

        boolean shouldUpdate;
        synchronized (frameLock) {
            shouldUpdate = frameAvailable;
            frameAvailable = false;
        }
        if (shouldUpdate && surfaceTexture != null) {
            try {
                surfaceTexture.updateTexImage();
                surfaceTexture.getTransformMatrix(texMatrix);
            } catch (Exception ignored) {
            }
        }

        rebuildMeshIfNeeded(curvedScreen, videoAspect);

        int eyeW = Math.max(1, surfaceWidth / 2);
        int eyeH = Math.max(1, surfaceHeight);
        ensureFbo(eyeW, eyeH);

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        renderEye(0, eyeW, eyeH, -1f);
        renderEye(eyeW, surfaceWidth - eyeW, eyeH, 1f);

        if (showDivider) {
            drawCenterDivider();
        }
    }

    private void renderEye(int vx, int vw, int vh, float eyeSide) {
        float autoFocus = clamp(1.0f / (float) Math.sqrt(clamp(screenSize, 0.5f, 2.0f)), 0.68f, 1.35f);
        float inwardPerEye = (0.085f - ipdOffset * 0.45f) * autoFocus;
        float eyeShift = eyeSide * inwardPerEye * 0.55f;
        float warpCenterShift = -eyeSide * inwardPerEye;

        if (!fboReady) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glViewport(vx, 0, vw, vh);
            drawScreen(vw, vh, eyeShift);
            return;
        }

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
        GLES20.glViewport(0, 0, fboWidth, fboHeight);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        drawScreen(fboWidth, fboHeight, eyeShift);

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(vx, 0, vw, vh);

        GLES20.glUseProgram(warpProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId);
        GLES20.glUniform1i(wTextureHandle, 0);
        GLES20.glUniform1f(wDistortionHandle, distortion);
        GLES20.glUniform1f(wCenterShiftHandle, warpCenterShift);

        quadVertexBuffer.position(0);
        GLES20.glEnableVertexAttribArray(wPositionHandle);
        GLES20.glVertexAttribPointer(wPositionHandle, 2, GLES20.GL_FLOAT, false, 0, quadVertexBuffer);

        quadTexCoordBuffer.position(0);
        GLES20.glEnableVertexAttribArray(wTexCoordHandle);
        GLES20.glVertexAttribPointer(wTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, quadTexCoordBuffer);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(wPositionHandle);
        GLES20.glDisableVertexAttribArray(wTexCoordHandle);
    }

    private void drawScreen(int width, int height, float eyeShiftX) {
        if (vertexBuffer == null || texCoordBuffer == null || indexBuffer == null) return;

        float aspect = (float) width / (float) Math.max(1, height);
        Matrix.perspectiveM(projectionMatrix, 0, 68f, aspect, 0.1f, 30f);

        Matrix.setLookAtM(viewMatrix, 0, eyeShiftX, 0f, 0f, eyeShiftX, 0f, -1f, 0f, 1f, 0f);

        if (headTracking && rotationSensor != null) {
            fillHeadViewMatrix(headMatrix);
        } else {
            Matrix.setIdentityM(headMatrix, 0);
        }

        float zoom = clamp(screenZoom, 0.5f, 2.0f);
        float screenZ = -clamp(3.2f / zoom, 1.5f, 6.8f);
        Matrix.multiplyMM(combinedView, 0, viewMatrix, 0, headMatrix, 0);

        Matrix.setIdentityM(modelMatrix, 0);
        Matrix.translateM(modelMatrix, 0, 0f, 0f, screenZ);
        Matrix.scaleM(modelMatrix, 0, screenSize, screenSize, 1.0f);

        Matrix.multiplyMM(mvMatrix, 0, combinedView, 0, modelMatrix, 0);
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0);

        GLES20.glUseProgram(screenProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId);
        GLES20.glUniform1i(sTextureHandle, 0);
        GLES20.glUniformMatrix4fv(sMvpHandle, 1, false, mvpMatrix, 0);
        GLES20.glUniformMatrix4fv(sTexMatrixHandle, 1, false, texMatrix, 0);

        vertexBuffer.position(0);
        GLES20.glEnableVertexAttribArray(sPositionHandle);
        GLES20.glVertexAttribPointer(sPositionHandle, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer);

        texCoordBuffer.position(0);
        GLES20.glEnableVertexAttribArray(sTexCoordHandle);
        GLES20.glVertexAttribPointer(sTexCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer);

        indexBuffer.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indexBuffer);

        GLES20.glDisableVertexAttribArray(sPositionHandle);
        GLES20.glDisableVertexAttribArray(sTexCoordHandle);
    }

    private void drawCenterDivider() {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight);
        GLES20.glUseProgram(dividerProgram);
        GLES20.glLineWidth(3f);
        GLES20.glUniform4f(dColorHandle, 1f, 1f, 1f, 0.35f);
        dividerVertexBuffer.position(0);
        GLES20.glEnableVertexAttribArray(dPositionHandle);
        GLES20.glVertexAttribPointer(dPositionHandle, 2, GLES20.GL_FLOAT, false, 0, dividerVertexBuffer);
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, 2);
        GLES20.glDisableVertexAttribArray(dPositionHandle);
    }

    public void onSurfaceDestroyed() {
        stopSensor();
        deleteFbo();
        try {
            if (videoSurface != null) {
                videoSurface.release();
                videoSurface = null;
            }
            if (surfaceTexture != null) {
                surfaceTexture.setOnFrameAvailableListener(null);
                surfaceTexture.release();
                surfaceTexture = null;
            }
        } catch (Exception ignored) {
        }
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, new int[]{oesTextureId}, 0);
            oesTextureId = 0;
        }
        if (screenProgram != 0) {
            GLES20.glDeleteProgram(screenProgram);
            screenProgram = 0;
        }
        if (warpProgram != 0) {
            GLES20.glDeleteProgram(warpProgram);
            warpProgram = 0;
        }
        if (dividerProgram != 0) {
            GLES20.glDeleteProgram(dividerProgram);
            dividerProgram = 0;
        }
    }

    private void rebuildMeshIfNeeded(boolean curved, float aspect) {
        if (builtCurved != null && builtCurved == curved && Math.abs(builtAspect - aspect) < 0.01f) {
            return;
        }
        builtCurved = curved;
        builtAspect = aspect;

        int cols = 32;
        int rows = 16;
        float baseHeight = 1.85f;
        float baseWidth = baseHeight * aspect;

        float[] vertices = new float[(cols + 1) * (rows + 1) * 3];
        float[] texCoords = new float[(cols + 1) * (rows + 1) * 2];
        short[] indices = new short[cols * rows * 6];

        float arcAngleRad = curved ? (float) (58.0 * Math.PI / 180.0) : 0f;
        float radius = (curved && arcAngleRad > 0f) ? (baseWidth / arcAngleRad) : 1f;

        int vi = 0;
        int ti = 0;
        for (int r = 0; r <= rows; r++) {
            float v = (float) r / rows;
            float y = (v - 0.5f) * baseHeight;
            for (int c = 0; c <= cols; c++) {
                float u = (float) c / cols;
                float x, z;
                if (curved) {
                    float angle = (u - 0.5f) * arcAngleRad;
                    x = radius * (float) Math.sin(angle);
                    z = radius * (1f - (float) Math.cos(angle));
                } else {
                    x = (u - 0.5f) * baseWidth;
                    z = 0f;
                }
                vertices[vi++] = x;
                vertices[vi++] = y;
                vertices[vi++] = z;
                texCoords[ti++] = u;
                texCoords[ti++] = v;
            }
        }

        int ii = 0;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                short p0 = (short) (r * (cols + 1) + c);
                short p1 = (short) (p0 + 1);
                short p2 = (short) ((r + 1) * (cols + 1) + c);
                short p3 = (short) (p2 + 1);
                indices[ii++] = p0;
                indices[ii++] = p1;
                indices[ii++] = p2;
                indices[ii++] = p1;
                indices[ii++] = p3;
                indices[ii++] = p2;
            }
        }

        vertexBuffer = floatBuffer(vertices);
        texCoordBuffer = floatBuffer(texCoords);
        indexBuffer = shortBuffer(indices);
        indexCount = indices.length;
    }

    private void ensureFbo(int width, int height) {
        int baseW = Math.max(64, width);
        int baseH = Math.max(64, height);
        float eyeAspect = (float) baseW / (float) baseH;
        int w;
        int h;
        if (vrRenderQuality == 0) {
            w = baseW;
            h = baseH;
        } else if (vrRenderQuality == 2) {
            // Supersample eye FBO to match stream height (up to 1440p), keeping exact eye aspect ratio
            int targetH = Math.max(baseH, Math.min(initialVideoHeight, 1440));
            int targetW = Math.round(targetH * eyeAspect);
            int maxFboDim = Math.min(Math.max(maxTextureSize, 1920), 2560);
            if (targetW > maxFboDim || targetH > maxFboDim) {
                float scale = Math.min((float) maxFboDim / targetW, (float) maxFboDim / targetH);
                targetW = Math.round(targetW * scale);
                targetH = Math.round(targetH * scale);
            }
            w = Math.max(64, targetW);
            h = Math.max(64, targetH);
        } else {
            // High 1.25x supersampling (default), capped safely at 2048
            int maxFboDim = Math.min(Math.max(maxTextureSize, 1920), 2048);
            int targetW = Math.round(baseW * 1.25f);
            int targetH = Math.round(baseH * 1.25f);
            if (targetW > maxFboDim || targetH > maxFboDim) {
                float scale = Math.min((float) maxFboDim / targetW, (float) maxFboDim / targetH);
                targetW = Math.round(targetW * scale);
                targetH = Math.round(targetH * scale);
            }
            w = Math.max(64, targetW);
            h = Math.max(64, targetH);
        }
        if (fboId != 0 && fboWidth == w && fboHeight == h) return;

        deleteFbo();
        fboWidth = w;
        fboHeight = h;

        int[] fbos = new int[1];
        GLES20.glGenFramebuffers(1, fbos, 0);
        fboId = fbos[0];

        int[] texs = new int[1];
        GLES20.glGenTextures(1, texs, 0);
        fboTextureId = texs[0];
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTextureId);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fboWidth, fboHeight, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        int[] rbs = new int[1];
        GLES20.glGenRenderbuffers(1, rbs, 0);
        fboDepthId = rbs[0];
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, fboDepthId);
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, fboWidth, fboHeight);

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, fboTextureId, 0);
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT,
                GLES20.GL_RENDERBUFFER, fboDepthId);
        fboReady = (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void deleteFbo() {
        fboReady = false;
        if (fboId != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{fboId}, 0);
            fboId = 0;
        }
        if (fboTextureId != 0) {
            GLES20.glDeleteTextures(1, new int[]{fboTextureId}, 0);
            fboTextureId = 0;
        }
        if (fboDepthId != 0) {
            GLES20.glDeleteRenderbuffers(1, new int[]{fboDepthId}, 0);
            fboDepthId = 0;
        }
    }

    // --- Row-major quaternion head tracking (exact verified math from HeadTracker.kt) ---

    @Override
    public void onSensorChanged(SensorEvent event) {
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values);
        int rotation = getDisplayRotation();
        int axisX, axisY;
        switch (rotation) {
            case Surface.ROTATION_90:
                axisX = SensorManager.AXIS_MINUS_Y;
                axisY = SensorManager.AXIS_X;
                break;
            case Surface.ROTATION_270:
                axisX = SensorManager.AXIS_Y;
                axisY = SensorManager.AXIS_MINUS_X;
                break;
            case Surface.ROTATION_180:
                axisX = SensorManager.AXIS_MINUS_X;
                axisY = SensorManager.AXIS_MINUS_Y;
                break;
            default:
                axisX = SensorManager.AXIS_X;
                axisY = SensorManager.AXIS_Y;
                break;
        }
        SensorManager.remapCoordinateSystem(rawMatrix, axisX, axisY, remappedMatrix);
        float[] q = matrixToQuatRowMajor(remappedMatrix);

        synchronized (sensorLock) {
            // If display rotated (e.g. portrait -> landscape or ROTATION_90 <-> ROTATION_270),
            // reset the reference pose and settle so no 90/180-degree tilt ever occurs.
            if (lastDisplayRotation != rotation) {
                lastDisplayRotation = rotation;
                hasReference = false;
                settlingSamples = 0;
            }

            float dtSec = (lastSampleNs > 0L && event.timestamp > lastSampleNs)
                    ? clamp((float) ((event.timestamp - lastSampleNs) / 1_000_000_000.0), 0.001f, 0.1f)
                    : 0.02f;

            currentQ = q;
            lastSampleNs = event.timestamp;
            hasSample = true;

            if (!hasReference) {
                settlingSamples++;
                if (settlingSamples < 4) {
                    // Let initial noisy samples settle before locking horizon
                    return;
                }
                refQ = quatConjugate(q);
                smoothedQ = new float[]{1f, 0f, 0f, 0f};
                sessionStartNs = event.timestamp;
                hasReference = true;
                return;
            }

            float[] rel = quatNormalize(quatMultiply(refQ, q));
            // Adaptive dt-normalized smoothing: steady on tiny jitter (<0.15 deg), instant on real turns
            float dot = Math.min(1f, Math.abs(
                    smoothedQ[0] * rel[0] + smoothedQ[1] * rel[1] +
                    smoothedQ[2] * rel[2] + smoothedQ[3] * rel[3]));
            float angleDeg = (float) Math.toDegrees(2.0 * Math.acos(dot));
            float rate = angleDeg < 0.18f ? 6.0f : (angleDeg < 0.8f ? 14.0f : 24.0f);
            float alpha = 1.0f - (float) Math.exp(-dtSec * rate);
            smoothedQ = quatNlerp(smoothedQ, rel, alpha);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private void fillHeadViewMatrix(float[] out) {
        float[] qCopy;
        float elapsedSec;
        synchronized (sensorLock) {
            if (!hasReference) {
                Matrix.setIdentityM(out, 0);
                return;
            }
            qCopy = smoothedQ.clone();
            elapsedSec = (sessionStartNs > 0L && lastSampleNs > sessionStartNs)
                    ? (float) ((lastSampleNs - sessionStartNs) / 1_000_000_000.0)
                    : 0f;
        }

        float[] driftQ = eulerToQuat(biasPitch * elapsedSec, biasYaw * elapsedSec, biasRoll * elapsedSec);
        float[] headQ = quatNormalize(quatMultiply(quatConjugate(driftQ), qCopy));

        if (invertPitch || invertYaw) {
            float[] e = quatToEuler(headQ);
            float p = invertPitch ? -e[0] : e[0];
            float y = invertYaw ? -e[1] : e[1];
            headQ = eulerToQuat(p, y, e[2]);
        }

        float sens = clamp(gyroSensitivity, 0.3f, 2.0f);
        if (Math.abs(sens - 1.0f) > 0.001f) {
            headQ = quatScaleAngle(headQ, sens);
        }

        quatToMatrix(quatConjugate(headQ), out);
    }

    @SuppressWarnings("deprecation")
    private int getDisplayRotation() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Display d = context.getDisplay();
                    if (d != null) return d.getRotation();
                } catch (UnsupportedOperationException ignored) {
                }
            }
            if (windowManager == null) return Surface.ROTATION_90;
            Display d = windowManager.getDefaultDisplay();
            return d != null ? d.getRotation() : Surface.ROTATION_90;
        } catch (Exception e) {
            return Surface.ROTATION_90;
        }
    }

    private static float[] matrixToQuatRowMajor(float[] m) {
        float m00 = m[0], m01 = m[1], m02 = m[2];
        float m10 = m[4], m11 = m[5], m12 = m[6];
        float m20 = m[8], m21 = m[9], m22 = m[10];
        float trace = m00 + m11 + m22;
        float w, x, y, z;
        if (trace > 0f) {
            float s = (float) Math.sqrt(trace + 1f) * 2f;
            w = 0.25f * s;
            x = (m21 - m12) / s;
            y = (m02 - m20) / s;
            z = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            float s = (float) Math.sqrt(1f + m00 - m11 - m22) * 2f;
            w = (m21 - m12) / s;
            x = 0.25f * s;
            y = (m01 + m10) / s;
            z = (m02 + m20) / s;
        } else if (m11 > m22) {
            float s = (float) Math.sqrt(1f + m11 - m00 - m22) * 2f;
            w = (m02 - m20) / s;
            x = (m01 + m10) / s;
            y = 0.25f * s;
            z = (m12 + m21) / s;
        } else {
            float s = (float) Math.sqrt(1f + m22 - m00 - m11) * 2f;
            w = (m10 - m01) / s;
            x = (m02 + m20) / s;
            y = (m12 + m21) / s;
            z = 0.25f * s;
        }
        return quatNormalize(new float[]{w, x, y, z});
    }

    private static float[] quatNormalize(float[] q) {
        float len = (float) Math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]);
        return len > 1e-6f ? new float[]{q[0] / len, q[1] / len, q[2] / len, q[3] / len} : new float[]{1f, 0f, 0f, 0f};
    }

    private static float[] quatConjugate(float[] q) {
        return new float[]{q[0], -q[1], -q[2], -q[3]};
    }

    private static float[] quatMultiply(float[] a, float[] b) {
        return new float[]{
                a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
                a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
                a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
                a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
        };
    }

    private static float[] quatNlerp(float[] a, float[] b, float t) {
        float bw = b[0], bx = b[1], by = b[2], bz = b[3];
        if (a[0] * bw + a[1] * bx + a[2] * by + a[3] * bz < 0f) {
            bw = -bw; bx = -bx; by = -by; bz = -bz;
        }
        return quatNormalize(new float[]{
                a[0] + (bw - a[0]) * t,
                a[1] + (bx - a[1]) * t,
                a[2] + (by - a[2]) * t,
                a[3] + (bz - a[3]) * t
        });
    }

    private static float[] quatScaleAngle(float[] q, float scale) {
        float w = q[0], x = q[1], y = q[2], z = q[3];
        if (w < 0f) { w = -w; x = -x; y = -y; z = -z; }
        float cw = clamp(w, -1f, 1f);
        float halfAngle = (float) Math.acos(cw);
        float sinHalf = (float) Math.sqrt(Math.max(0f, 1f - cw * cw));
        if (sinHalf < 1e-5f) return new float[]{1f, 0f, 0f, 0f};
        float nh = halfAngle * scale;
        float ratio = (float) Math.sin(nh) / sinHalf;
        return quatNormalize(new float[]{(float) Math.cos(nh), x * ratio, y * ratio, z * ratio});
    }

    private static float[] eulerToQuat(float pitch, float yaw, float roll) {
        float cy = (float) Math.cos(yaw * 0.5f), sy = (float) Math.sin(yaw * 0.5f);
        float cp = (float) Math.cos(pitch * 0.5f), sp = (float) Math.sin(pitch * 0.5f);
        float cr = (float) Math.cos(roll * 0.5f), sr = (float) Math.sin(roll * 0.5f);
        return quatNormalize(new float[]{
                cr * cp * cy + sr * sp * sy,
                cr * sp * cy + sr * cp * sy,
                cr * cp * sy - sr * sp * cy,
                sr * cp * cy - cr * sp * sy
        });
    }

    private static float[] quatToEuler(float[] q) {
        float w = q[0], x = q[1], y = q[2], z = q[3];
        float pitch = (float) Math.asin(clamp(2f * (w * x - y * z), -1f, 1f));
        float yaw = (float) Math.atan2(2f * (w * y + z * x), 1f - 2f * (x * x + y * y));
        float roll = (float) Math.atan2(2f * (w * z + x * y), 1f - 2f * (x * x + z * z));
        return new float[]{pitch, yaw, roll};
    }

    private static void quatToMatrix(float[] q, float[] out) {
        float w = q[0], x = q[1], y = q[2], z = q[3];
        float xx = x * x, yy = y * y, zz = z * z;
        float xy = x * y, xz = x * z, yz = y * z;
        float wx = w * x, wy = w * y, wz = w * z;
        out[0] = 1f - 2f * (yy + zz); out[1] = 2f * (xy + wz);      out[2] = 2f * (xz - wy);      out[3] = 0f;
        out[4] = 2f * (xy - wz);      out[5] = 1f - 2f * (xx + zz); out[6] = 2f * (yz + wx);      out[7] = 0f;
        out[8] = 2f * (xz + wy);      out[9] = 2f * (yz - wx);      out[10] = 1f - 2f * (xx + yy); out[11] = 0f;
        out[12] = 0f;                 out[13] = 0f;                 out[14] = 0f;                  out[15] = 1f;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int createOesTexture() {
        int[] texs = new int[1];
        GLES20.glGenTextures(1, texs, 0);
        int id = texs[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        return id;
    }

    private static int createProgram(String vsSrc, String fsSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        return prog;
    }

    private static int compileShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        return shader;
    }

    private static FloatBuffer floatBuffer(float[] data) {
        FloatBuffer b = ByteBuffer.allocateDirect(data.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(data).position(0);
        return b;
    }

    private static ShortBuffer shortBuffer(short[] data) {
        ShortBuffer b = ByteBuffer.allocateDirect(data.length * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        b.put(data).position(0);
        return b;
    }

    private static final String SCREEN_VERTEX_SHADER =
            "uniform mat4 uMvpMatrix;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTexCoord;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  gl_Position = uMvpMatrix * aPosition;\n" +
            "  vTexCoord = (uTexMatrix * aTexCoord).xy;\n" +
            "}\n";

    private static final String SCREEN_FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision highp float;\n" +
            "varying vec2 vTexCoord;\n" +
            "uniform samplerExternalOES sTexture;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(sTexture, vTexCoord);\n" +
            "}\n";

    private static final String WARP_VERTEX_SHADER =
            "attribute vec2 aPosition;\n" +
            "attribute vec2 aTexCoord;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "  vTexCoord = aTexCoord;\n" +
            "}\n";

    private static final String WARP_FRAGMENT_SHADER =
            "precision highp float;\n" +
            "varying vec2 vTexCoord;\n" +
            "uniform sampler2D sTexture;\n" +
            "uniform float uDistortion;\n" +
            "uniform float uCenterShift;\n" +
            "void main() {\n" +
            "  vec2 center = vec2(0.5 + uCenterShift, 0.5);\n" +
            "  vec2 p = (vTexCoord - center) * 2.0;\n" +
            "  float r2 = dot(p, p);\n" +
            "  float scale = 1.0 + (uDistortion * 0.55) * r2 + (uDistortion * 0.25) * r2 * r2;\n" +
            "  vec2 uv = (p * scale) * 0.5 + vec2(0.5, 0.5);\n" +
            "  if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {\n" +
            "    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);\n" +
            "  } else {\n" +
            "    gl_FragColor = texture2D(sTexture, uv);\n" +
            "  }\n" +
            "}\n";

    private static final String DIVIDER_VERTEX_SHADER =
            "attribute vec2 aPosition;\n" +
            "void main() { gl_Position = vec4(aPosition, 0.0, 1.0); }\n";

    private static final String DIVIDER_FRAGMENT_SHADER =
            "precision mediump float;\n" +
            "uniform vec4 uColor;\n" +
            "void main() { gl_FragColor = uColor; }\n";
}
