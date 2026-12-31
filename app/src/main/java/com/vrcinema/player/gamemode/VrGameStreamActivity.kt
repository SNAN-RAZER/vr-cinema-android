package com.vrcinema.player.gamemode

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.vrcinema.player.DisplayAudioOptimizer
import com.vrcinema.player.HeadTracker
import com.vrcinema.player.databinding.ActivityVrGameStreamBinding
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IVLCVout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Isolated low-latency VR Game Stream viewer.
 * Uses ultra-low-latency LibVLC buffering + VrGameRenderer (2D VR or native SBS 3D)
 * + shared HeadTracker + brightness/volume vertical swipe gestures + double-tap recenter.
 */
class VrGameStreamActivity : AppCompatActivity(), IVLCVout.OnNewVideoLayoutListener {

    private lateinit var binding: ActivityVrGameStreamBinding
    private lateinit var prefs: GameModePrefs
    private lateinit var profile: GameStreamProfile
    private lateinit var headTracker: HeadTracker
    private lateinit var renderer: VrGameRenderer
    private lateinit var gestureDetector: GestureDetector
    private lateinit var audioManager: AudioManager

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var streamUrl = ""
    private var streamTitle = "VR Game Stream"
    private var lastViewportW = 1920
    private var lastViewportH = 1080
    private var controlsVisible = true

    private var touchSlop = 24
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeMode = SWIPE_NONE
    private var swipeStartBrightness = 0.95f
    private var swipeStartVolume = 0
    private var maxStreamVolume = 15

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val hideGestureHudRunnable = Runnable { binding.gameGestureHud.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityVrGameStreamBinding.inflate(layoutInflater)
        setContentView(binding.root)

        streamUrl = intent.getStringExtra(EXTRA_STREAM_URL).orEmpty()
        streamTitle = intent.getStringExtra(EXTRA_STREAM_TITLE) ?: "VR Game Stream"
        if (streamUrl.isBlank()) {
            Toast.makeText(this, "No game stream URL provided", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        prefs = GameModePrefs(this)
        profile = prefs.loadProfile()
        headTracker = HeadTracker(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxStreamVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val caps = DisplayAudioOptimizer.detectCapabilities(this)
        DisplayAudioOptimizer.applyOptimalDisplayMode(this, caps, true)

        binding.txtGameStreamTitle.text = streamTitle

        setupGlSurfaceView()
        setupControls()
        syncUi()
        hideSystemBars()
        scheduleAutoHide()
    }

    private fun setupGlSurfaceView() {
        renderer = VrGameRenderer(
            headTracker = headTracker,
            onSurfaceReady = { st -> runOnUiThread { attachVlc(st) } },
            onViewportChanged = { w, h ->
                runOnUiThread {
                    lastViewportW = w.coerceAtLeast(1)
                    lastViewportH = h.coerceAtLeast(1)
                    mediaPlayer?.vlcVout?.setWindowSize(lastViewportW, lastViewportH)
                }
            }
        )
        renderer.profile = profile

        binding.gameGlSurfaceView.setEGLContextClientVersion(2)
        binding.gameGlSurfaceView.preserveEGLContextOnPause = true
        binding.gameGlSurfaceView.setRenderer(renderer)
        binding.gameGlSurfaceView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                headTracker.recenter()
                binding.gameGlSurfaceView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                Toast.makeText(this@VrGameStreamActivity, "Screen recentered", Toast.LENGTH_SHORT).show()
                return true
            }
        })

        val touchHandler = View.OnTouchListener { view, event -> handleTouch(view, event) }
        binding.gameGlSurfaceView.setOnTouchListener(touchHandler)
        binding.gameControlsOverlay.setOnTouchListener(touchHandler)
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeStartX = event.x
                swipeStartY = event.y
                swipeMode = SWIPE_NONE
                swipeStartBrightness = profile.brightness
                swipeStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                gestureDetector.onTouchEvent(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - swipeStartX
                val dy = swipeStartY - event.y
                if (swipeMode == SWIPE_NONE) {
                    if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.25f) {
                        swipeMode = if (swipeStartX < view.width * 0.5f) SWIPE_BRIGHTNESS else SWIPE_VOLUME
                        mainHandler.removeCallbacks(hideControlsRunnable)
                    } else {
                        gestureDetector.onTouchEvent(event)
                        return true
                    }
                }
                val travel = (view.height * 0.65f).coerceAtLeast(240f)
                val delta = dy / travel
                if (swipeMode == SWIPE_BRIGHTNESS) {
                    val b = (swipeStartBrightness + delta).coerceIn(0.10f, 1.0f)
                    profile = profile.copy(brightness = b)
                    val lp = window.attributes
                    lp.screenBrightness = b
                    window.attributes = lp
                    showGestureHud("Brightness", (b * 100f).roundToInt().coerceIn(10, 100))
                } else if (swipeMode == SWIPE_VOLUME) {
                    val vol = (swipeStartVolume + delta * maxStreamVolume).roundToInt().coerceIn(0, maxStreamVolume)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
                    showGestureHud("Volume", ((vol.toFloat() / maxStreamVolume) * 100f).roundToInt().coerceIn(0, 100))
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swipeMode != SWIPE_NONE) {
                    if (swipeMode == SWIPE_BRIGHTNESS) prefs.saveProfile(profile)
                    if (controlsVisible) scheduleAutoHide()
                    swipeMode = SWIPE_NONE
                    return true
                }
                gestureDetector.onTouchEvent(event)
                return true
            }
        }
        return gestureDetector.onTouchEvent(event)
    }

    private fun showGestureHud(label: String, pct: Int) {
        binding.txtGameGestureLabel.text = label
        binding.txtGameGestureValue.text = "$pct%"
        binding.progressGameGesture.progress = pct.coerceIn(0, 100)
        binding.gameGestureHud.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideGestureHudRunnable)
        mainHandler.postDelayed(hideGestureHudRunnable, 1100L)
    }

    private fun attachVlc(surfaceTexture: SurfaceTexture) {
        if (isFinishing || isDestroyed) return
        val w = binding.gameGlSurfaceView.width.takeIf { it > 0 } ?: lastViewportW
        val h = binding.gameGlSurfaceView.height.takeIf { it > 0 } ?: lastViewportH
        lastViewportW = w
        lastViewportH = h

        val existing = mediaPlayer
        if (existing != null) {
            val vout = existing.vlcVout
            if (vout.areViewsAttached()) vout.detachViews()
            vout.setVideoSurface(surfaceTexture)
            vout.attachViews(this)
            vout.setWindowSize(w, h)
            return
        }

        try {
            val cacheMs = if (profile.lowLatencyMode) 40 else 250
            val options = arrayListOf(
                "--network-caching=$cacheMs",
                "--live-caching=$cacheMs",
                "--file-caching=$cacheMs",
                "--clock-jitter=0",
                "--clock-synchro=0",
                "--avcodec-hw=any",
                "--avcodec-threads=0",
                "--aout=audiotrack",
                "--audio-resampler=soxr",
                "--no-audio-time-stretch"
            )
            val vlc = LibVLC(this, options)
            val mp = MediaPlayer(vlc)
            mp.setEventListener { event ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (event.type) {
                        MediaPlayer.Event.Buffering -> {
                            binding.gameProgressBuffering.visibility =
                                if (event.buffering < 100f) View.VISIBLE else View.GONE
                        }
                        MediaPlayer.Event.Playing -> {
                            binding.gameProgressBuffering.visibility = View.GONE
                        }
                        MediaPlayer.Event.EncounteredError -> {
                            binding.gameProgressBuffering.visibility = View.GONE
                            Toast.makeText(
                                this@VrGameStreamActivity,
                                "Cannot connect to $streamUrl — Apollo/Sunshine hosts require Artemis/Moonlight (not port 8554).",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }

            val vout = mp.vlcVout
            vout.setVideoSurface(surfaceTexture)
            vout.attachViews(this)
            vout.setWindowSize(w, h)

            val media = Media(vlc, Uri.parse(streamUrl))
            media.setHWDecoderEnabled(true, false)
            mp.media = media
            media.release()
            mp.play()

            libVLC = vlc
            mediaPlayer = mp
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Stream error: ${e.localizedMessage ?: "unknown"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onNewVideoLayout(
        vlcVout: IVLCVout,
        width: Int,
        height: Int,
        visibleWidth: Int,
        visibleHeight: Int,
        sarNum: Int,
        sarDen: Int
    ) {
        val w = if (visibleWidth > 0) visibleWidth else width
        val h = if (visibleHeight > 0) visibleHeight else height
        if (w > 0 && h > 0) {
            val aspectW = if (sarNum > 0 && sarDen > 0) {
                ((w.toFloat() * sarNum.toFloat()) / sarDen.toFloat()).roundToInt()
            } else w
            renderer.setVideoSize(aspectW, h)
        }
    }

    private fun setupControls() {
        binding.btnGameStreamBack.setOnClickListener { finish() }

        binding.btnToggleSbs.setOnClickListener {
            profile = profile.copy(sbsStereo = !profile.sbsStereo)
            saveAndSync()
            scheduleAutoHide()
        }

        binding.btnGameRecenter.setOnClickListener {
            headTracker.recenter()
            Toast.makeText(this, "Screen recentered", Toast.LENGTH_SHORT).show()
            scheduleAutoHide()
        }

        binding.btnGameSettings.setOnClickListener {
            val showing = binding.gameSettingsPanel.visibility == View.VISIBLE
            binding.gameSettingsPanel.visibility = if (showing) View.GONE else View.VISIBLE
            if (!showing) mainHandler.removeCallbacks(hideControlsRunnable) else scheduleAutoHide()
        }

        binding.seekGameSize.setOnSeekBarChangeListener(simpleSeek { p ->
            profile = profile.copy(screenSize = 0.50f + p / 100f)
            saveAndSync()
        })
        binding.seekGameZoom.setOnSeekBarChangeListener(simpleSeek { p ->
            profile = profile.copy(screenZoom = 0.50f + p / 100f)
            saveAndSync()
        })
        binding.seekGameDistortion.setOnSeekBarChangeListener(simpleSeek { p ->
            profile = profile.copy(distortion = p / 100f)
            saveAndSync()
        })
        binding.seekGameIpd.setOnSeekBarChangeListener(simpleSeek { p ->
            profile = profile.copy(ipdOffset = (p - 50) / 200f)
            saveAndSync()
        })

        binding.switchStreamSbs.setOnCheckedChangeListener { _, checked ->
            profile = profile.copy(sbsStereo = checked)
            saveAndSync()
        }
        binding.switchStreamCurved.setOnCheckedChangeListener { _, checked ->
            profile = profile.copy(curvedScreen = checked)
            saveAndSync()
        }
        binding.switchStreamGyro.setOnCheckedChangeListener { _, checked ->
            profile = profile.copy(headTracking = checked)
            if (checked) headTracker.recenter()
            saveAndSync()
        }
    }

    private fun saveAndSync() {
        prefs.saveProfile(profile)
        syncUi()
    }

    private fun syncUi() {
        renderer.profile = profile
        val lp = window.attributes
        val b = profile.brightness.coerceIn(0.10f, 1.0f)
        if (abs(lp.screenBrightness - b) > 0.005f) {
            lp.screenBrightness = b
            window.attributes = lp
        }

        binding.btnToggleSbs.text = if (profile.sbsStereo) "SBS 3D" else "2D VR"
        binding.txtGameSizeLabel.text = "Screen Size: ${(profile.screenSize * 100).roundToInt()}%"
        binding.txtGameZoomLabel.text = "Zoom In / Out: ${(profile.screenZoom * 100).roundToInt()}%"
        binding.txtGameDistortionLabel.text = "Lens Distortion: ${(profile.distortion * 100).roundToInt()}%"
        binding.txtGameIpdLabel.text = "Eye Separation (IPD): ${(profile.ipdOffset * 400).roundToInt()}%"

        binding.seekGameSize.progress = ((profile.screenSize - 0.50f) * 100f).roundToInt().coerceIn(0, 150)
        binding.seekGameZoom.progress = ((profile.screenZoom - 0.50f) * 100f).roundToInt().coerceIn(0, 150)
        binding.seekGameDistortion.progress = (profile.distortion * 100f).roundToInt().coerceIn(0, 60)
        binding.seekGameIpd.progress = (profile.ipdOffset * 200f + 50f).roundToInt().coerceIn(0, 100)

        if (binding.switchStreamSbs.isChecked != profile.sbsStereo) {
            binding.switchStreamSbs.isChecked = profile.sbsStereo
        }
        if (binding.switchStreamCurved.isChecked != profile.curvedScreen) {
            binding.switchStreamCurved.isChecked = profile.curvedScreen
        }
        if (binding.switchStreamGyro.isChecked != profile.headTracking) {
            binding.switchStreamGyro.isChecked = profile.headTracking
        }

        val pads = GameStreamBridge.getConnectedGamepadNames()
        binding.txtGameHudPad.text = if (pads.isEmpty()) "Pad: None" else "Pad: ${pads.first()}"
        binding.txtGameHudLatency.text = if (profile.lowLatencyMode) "Ultra-Low 40ms" else "Buffered 250ms"
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        binding.gameControlsOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            binding.gameSettingsPanel.visibility = View.GONE
            mainHandler.removeCallbacks(hideControlsRunnable)
            hideSystemBars()
        } else {
            scheduleAutoHide()
        }
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (binding.gameSettingsPanel.visibility != View.VISIBLE) {
            mainHandler.postDelayed(hideControlsRunnable, 3500L)
        }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.insetsController?.let { c ->
                c.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
        }
    }

    private fun simpleSeek(onChange: (Int) -> Unit) =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                mainHandler.removeCallbacks(hideControlsRunnable)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        headTracker.start()
        binding.gameGlSurfaceView.onResume()
        syncUi()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        mediaPlayer?.let { if (it.isPlaying) it.pause() }
        headTracker.stop()
        binding.gameGlSurfaceView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        mediaPlayer?.let { mp ->
            try {
                mp.stop()
                if (mp.vlcVout.areViewsAttached()) mp.vlcVout.detachViews()
            } catch (_: Exception) {
            }
            mp.release()
        }
        mediaPlayer = null
        libVLC?.release()
        libVLC = null
        binding.gameGlSurfaceView.queueEvent { renderer.release() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_STREAM_TITLE = "extra_stream_title"
        private const val SWIPE_NONE = 0
        private const val SWIPE_BRIGHTNESS = 1
        private const val SWIPE_VOLUME = 2
    }
}
