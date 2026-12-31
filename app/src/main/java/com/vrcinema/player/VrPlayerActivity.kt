package com.vrcinema.player

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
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
import com.vrcinema.player.databinding.ActivityVrPlayerBinding
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IVLCVout
import kotlin.math.roundToInt

class VrPlayerActivity : AppCompatActivity(), IVLCVout.OnNewVideoLayoutListener {

    private lateinit var binding: ActivityVrPlayerBinding
    private lateinit var prefs: VrPreferences
    private lateinit var headTracker: HeadTracker
    private lateinit var renderer: VrCinemaRenderer
    private lateinit var settings: VrSettings
    private lateinit var gestureDetector: GestureDetector
    private lateinit var audioManager: AudioManager
    private lateinit var hardwareCaps: HardwareCapabilities
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var resumeAfterFocusGain = false
    private var hasEnded = false
    private var touchSlop = 24
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeMode = SWIPE_NONE
    private var swipeStartBrightness = 0.95f
    private var swipeStartVolume = 0
    private var maxStreamVolume = 15

    private var libVLC: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var contentPfd: ParcelFileDescriptor? = null
    private var lastViewportW = 1920
    private var lastViewportH = 1080

    private var videoUriString: String = ""
    private var videoTitle: String = "Video"
    private var isMuted = false
    private var isScrubbing = false
    private var controlsVisible = true
    private var pendingResumeSeekMs = 0L
    private var hasAppliedResumeSeek = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val hideGestureHudRunnable = Runnable { binding.gestureHud.visibility = View.GONE }
    private val progressUpdateRunnable = object : Runnable {
        override fun run() {
            updatePlaybackProgress()
            mainHandler.postDelayed(this, 400L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityVrPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = VrPreferences(this)
        settings = prefs.loadSettings()
        headTracker = HeadTracker(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxStreamVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        hardwareCaps = DisplayAudioOptimizer.detectCapabilities(this)
        DisplayAudioOptimizer.applyOptimalDisplayMode(this, hardwareCaps, settings.autoHdrDisplay)
        binding.txtHardwareBadge.text = hardwareCaps.toSummaryBadge()

        resolveIncomingVideo()
        if (videoUriString.isEmpty()) {
            Toast.makeText(this, R.string.playback_error, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        pendingResumeSeekMs = prefs.getLastPosition(videoUriString)
        binding.txtPlayerTitle.text = videoTitle

        setupGlSurfaceView()
        setupControls()
        setupSettingsPanel()
        applySettingsToUiAndRenderer()
        hideSystemBars()
        scheduleAutoHide()
    }

    private fun resolveIncomingVideo() {
        val extraUri = intent.getStringExtra(EXTRA_VIDEO_URI)
        if (!extraUri.isNullOrBlank()) {
            videoUriString = extraUri
            videoTitle = intent.getStringExtra(EXTRA_VIDEO_TITLE) ?: "Video"
            return
        }

        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                videoUriString = uri.toString()
                videoTitle = queryDisplayName(uri)
            }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                } ?: return
                videoUriString = uri.toString()
                videoTitle = queryDisplayName(uri)
            }
        }
    }

    private fun setupGlSurfaceView() {
        renderer = VrCinemaRenderer(
            headTracker = headTracker,
            onSurfaceReady = { surfaceTexture: SurfaceTexture ->
                runOnUiThread {
                    attachPlayerToSurface(surfaceTexture)
                }
            },
            onViewportChanged = { width: Int, height: Int ->
                runOnUiThread {
                    lastViewportW = width.coerceAtLeast(1)
                    lastViewportH = height.coerceAtLeast(1)
                    mediaPlayer?.vlcVout?.setWindowSize(lastViewportW, lastViewportH)
                }
            }
        )
        renderer.settings = settings

        binding.glSurfaceView.setEGLContextClientVersion(2)
        binding.glSurfaceView.preserveEGLContextOnPause = true
        binding.glSurfaceView.setRenderer(renderer)
        binding.glSurfaceView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                headTracker.recenter()
                binding.glSurfaceView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                Toast.makeText(this@VrPlayerActivity, "Screen recentered", Toast.LENGTH_SHORT).show()
                return true
            }
        })

        val touchHandler = View.OnTouchListener { view, event ->
            handlePlayerTouch(view, event)
        }
        binding.glSurfaceView.setOnTouchListener(touchHandler)
        // Also support double-tap to recenter and vertical swipes when controls overlay is visible
        binding.controlsOverlay.setOnTouchListener(touchHandler)
    }

    private fun handlePlayerTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeStartX = event.x
                swipeStartY = event.y
                swipeMode = SWIPE_NONE
                swipeStartBrightness = settings.brightness
                swipeStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                gestureDetector.onTouchEvent(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - swipeStartX
                val dy = swipeStartY - event.y // positive when swiping UP
                if (swipeMode == SWIPE_NONE) {
                    if (kotlin.math.abs(dy) > touchSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.25f) {
                        swipeMode = if (swipeStartX < view.width * 0.5f) {
                            SWIPE_BRIGHTNESS
                        } else {
                            SWIPE_VOLUME
                        }
                        mainHandler.removeCallbacks(hideControlsRunnable)
                    } else {
                        gestureDetector.onTouchEvent(event)
                        return true
                    }
                }

                val travelHeight = (view.height * 0.65f).coerceAtLeast(240f)
                val deltaFraction = dy / travelHeight

                when (swipeMode) {
                    SWIPE_BRIGHTNESS -> {
                        val newBrightness = (swipeStartBrightness + deltaFraction).coerceIn(0.10f, 1.0f)
                        settings = settings.copy(brightness = newBrightness)
                        val lp = window.attributes
                        lp.screenBrightness = newBrightness
                        window.attributes = lp
                        val pct = (newBrightness * 100f).roundToInt().coerceIn(10, 100)
                        binding.txtBrightnessLabel.text = "Brightness: $pct%"
                        binding.seekBrightness.progress = (pct - 10).coerceIn(0, 90)
                        showGestureHud("Brightness", pct)
                    }

                    SWIPE_VOLUME -> {
                        val targetVol = (swipeStartVolume + deltaFraction * maxStreamVolume)
                            .roundToInt()
                            .coerceIn(0, maxStreamVolume)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                        if (targetVol > 0 && isMuted) {
                            isMuted = false
                            mediaPlayer?.volume = settings.audioBoostPercent
                            binding.btnMute.setImageResource(R.drawable.ic_volume_up)
                        }
                        val pct = ((targetVol.toFloat() / maxStreamVolume) * 100f).roundToInt().coerceIn(0, 100)
                        showGestureHud("Volume", pct)
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swipeMode == SWIPE_BRIGHTNESS) {
                    prefs.saveSettings(settings)
                    if (controlsVisible) scheduleAutoHide()
                    swipeMode = SWIPE_NONE
                    return true
                }
                if (swipeMode == SWIPE_VOLUME) {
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

    private fun showGestureHud(label: String, percent: Int) {
        binding.txtGestureHudLabel.text = label
        binding.txtGestureHudValue.text = "$percent%"
        binding.progressGestureHud.progress = percent.coerceIn(0, 100)
        binding.gestureHud.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideGestureHudRunnable)
        mainHandler.postDelayed(hideGestureHudRunnable, 1100L)
    }

    private fun attachPlayerToSurface(surfaceTexture: SurfaceTexture) {
        if (isFinishing || isDestroyed) return

        val viewW = binding.glSurfaceView.width.takeIf { it > 0 } ?: lastViewportW
        val viewH = binding.glSurfaceView.height.takeIf { it > 0 } ?: lastViewportH
        lastViewportW = viewW
        lastViewportH = viewH

        val existingPlayer = mediaPlayer
        if (existingPlayer != null) {
            val vout = existingPlayer.vlcVout
            if (vout.areViewsAttached()) {
                vout.detachViews()
            }
            vout.setVideoSurface(surfaceTexture)
            vout.attachViews(this)
            vout.setWindowSize(viewW, viewH)
            return
        }

        initVlcPlayer(surfaceTexture, viewW, viewH)
    }

    private fun initVlcPlayer(surfaceTexture: SurfaceTexture, viewW: Int, viewH: Int) {
        try {
            val options = arrayListOf(
                // Smooth 4K local & streaming buffers + hardware acceleration with multi-thread fallback
                "--file-caching=2000",
                "--network-caching=3000",
                "--no-audio-time-stretch",
                "--avcodec-hw=any",
                "--avcodec-threads=0",
                "--aout=audiotrack",
                "--audio-desync=0"
            )
            if (settings.hiResAudio) {
                // High-precision SoX resampler for cleaner Hi-Res / 24-bit / multi-channel audio
                options.add("--audio-resampler=soxr")
            }
            val vlc = LibVLC(this, options)
            val mp = MediaPlayer(vlc)

            mp.setEventListener { event ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (event.type) {
                        MediaPlayer.Event.Buffering -> {
                            val pct = event.buffering
                            binding.progressBuffering.visibility =
                                if (pct < 100f) View.VISIBLE else View.GONE
                        }
                        MediaPlayer.Event.Playing -> {
                            hasEnded = false
                            binding.progressBuffering.visibility = View.GONE
                            binding.btnPlayPause.setImageResource(R.drawable.ic_pause)
                            if (!hasAppliedResumeSeek && pendingResumeSeekMs > 2000L) {
                                hasAppliedResumeSeek = true
                                mp.time = pendingResumeSeekMs
                            }
                            updatePlaybackProgress()
                        }
                        MediaPlayer.Event.Paused -> {
                            binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                        }
                        MediaPlayer.Event.EndReached -> {
                            hasEnded = true
                            binding.btnPlayPause.setImageResource(R.drawable.ic_play)
                            prefs.saveRecentVideo(videoUriString, videoTitle, 0L)
                        }
                        MediaPlayer.Event.EncounteredError -> {
                            binding.progressBuffering.visibility = View.GONE
                            Toast.makeText(
                                this@VrPlayerActivity,
                                getString(R.string.playback_error),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }

            val vout = mp.vlcVout
            vout.setVideoSurface(surfaceTexture)
            vout.attachViews(this)
            vout.setWindowSize(viewW, viewH)

            val uri = Uri.parse(videoUriString)
            val media: Media = if (uri.scheme.equals("content", ignoreCase = true)) {
                val pfd = contentResolver.openFileDescriptor(uri, "r")
                    ?: throw IllegalStateException("Unable to open video file descriptor")
                contentPfd = pfd
                Media(vlc, pfd.fileDescriptor)
            } else {
                Media(vlc, uri)
            }

            // Hardware decoding enabled with automatic software fallback unless user forces software decoding
            val useHardware = !settings.softwareDecoder
            media.setHWDecoderEnabled(useHardware, false)
            mp.media = media
            media.release()

            mp.volume = if (isMuted) 0 else settings.audioBoostPercent
            requestAudioFocus()
            mp.play()

            libVLC = vlc
            mediaPlayer = mp
        } catch (e: Exception) {
            binding.progressBuffering.visibility = View.GONE
            Toast.makeText(
                this,
                "${getString(R.string.playback_error)}: ${e.localizedMessage ?: "unknown"}",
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
            } else {
                w
            }
            renderer.setVideoSize(aspectW, h)
        }
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnToggleVrMode.setOnClickListener {
            settings = settings.copy(vrMode = !settings.vrMode)
            saveAndApplySettings()
            scheduleAutoHide()
        }

        binding.btnRecenter.setOnClickListener {
            headTracker.recenter()
            Toast.makeText(this, "Screen recentered", Toast.LENGTH_SHORT).show()
            scheduleAutoHide()
        }

        binding.btnSettings.setOnClickListener {
            val showing = binding.settingsPanel.visibility == View.VISIBLE
            binding.settingsPanel.visibility = if (showing) View.GONE else View.VISIBLE
            if (!showing) {
                mainHandler.removeCallbacks(hideControlsRunnable)
            } else {
                scheduleAutoHide()
            }
        }

        binding.txtTrackingBadge.setOnClickListener {
            settings = settings.copy(headTracking = !settings.headTracking)
            if (settings.headTracking) {
                headTracker.recenter()
            }
            saveAndApplySettings()
            scheduleAutoHide()
        }

        binding.btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (mp.isPlaying) {
                mp.pause()
            } else {
                if (mp.playerState == IMedia.State.Ended) {
                    mp.stop()
                }
                mp.play()
            }
            scheduleAutoHide()
        }

        binding.btnRewind.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            val target = (mp.time - 10_000L).coerceAtLeast(0L)
            mp.time = target
            updatePlaybackProgress()
            scheduleAutoHide()
        }

        binding.btnForward.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            val length = mp.length
            val target = mp.time + 10_000L
            mp.time = if (length > 0L) target.coerceAtMost(length) else target
            updatePlaybackProgress()
            scheduleAutoHide()
        }

        binding.btnMute.setOnClickListener {
            isMuted = !isMuted
            mediaPlayer?.volume = if (isMuted) 0 else settings.audioBoostPercent
            binding.btnMute.setImageResource(
                if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume_up
            )
            scheduleAutoHide()
        }

        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = mediaPlayer?.length ?: 0L
                    if (dur > 0L) {
                        val previewPos = (dur * progress) / 1000L
                        binding.txtCurrentTime.text = formatTime(previewPos)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isScrubbing = true
                mainHandler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isScrubbing = false
                val mp = mediaPlayer
                val dur = mp?.length ?: 0L
                if (mp != null && dur > 0L && seekBar != null) {
                    mp.time = (dur * seekBar.progress) / 1000L
                }
                scheduleAutoHide()
            }
        })
    }

    private fun setupSettingsPanel() {
        binding.seekBrightness.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            // 0..90 -> 0.10..1.00
            val brightness = 0.10f + (progress / 100f)
            settings = settings.copy(brightness = brightness)
            saveAndApplySettings()
        })

        binding.seekScreenSize.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            // 0..150 -> 0.50..2.00
            val size = 0.50f + (progress / 100f)
            settings = settings.copy(screenSize = size)
            saveAndApplySettings()
        })

        binding.seekScreenZoom.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            // 0..150 -> 0.50..2.00
            val zoom = 0.50f + (progress / 100f)
            settings = settings.copy(screenZoom = zoom)
            saveAndApplySettings()
        })

        binding.seekIpd.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            val ipd = (progress - 50) / 200f
            settings = settings.copy(ipdOffset = ipd)
            saveAndApplySettings()
        })

        binding.seekDistortion.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            val dist = progress / 100f
            settings = settings.copy(distortion = dist)
            saveAndApplySettings()
        })

        binding.switchCurved.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(curvedScreen = isChecked)
            saveAndApplySettings()
        }

        binding.switchHeadTracking.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(headTracking = isChecked)
            if (isChecked) {
                headTracker.recenter()
            }
            saveAndApplySettings()
        }

        binding.switchDivider.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(showDivider = isChecked)
            saveAndApplySettings()
        }

        binding.switchSoftwareDecoder.setOnCheckedChangeListener { _, isChecked ->
            if (settings.softwareDecoder != isChecked) {
                settings = settings.copy(softwareDecoder = isChecked)
                saveAndApplySettings()
                reloadCurrentMediaWithDecoder()
            }
        }

        binding.switchAutoHdr.setOnCheckedChangeListener { _, isChecked ->
            if (settings.autoHdrDisplay != isChecked) {
                settings = settings.copy(autoHdrDisplay = isChecked)
                saveAndApplySettings()
                DisplayAudioOptimizer.applyOptimalDisplayMode(this, hardwareCaps, isChecked)
            }
        }

        binding.switchHiResAudio.setOnCheckedChangeListener { _, isChecked ->
            if (settings.hiResAudio != isChecked) {
                settings = settings.copy(hiResAudio = isChecked)
                saveAndApplySettings()
                Toast.makeText(
                    this,
                    if (isChecked) "Hi-Res SoX audio enabled (applies on next open)" else "Standard audio resampler (applies on next open)",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.seekAudioBoost.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            // 0..150 -> 50..200%
            val boost = 50 + progress
            settings = settings.copy(audioBoostPercent = boost)
            if (!isMuted) {
                mediaPlayer?.volume = boost
            }
            saveAndApplySettings()
        })

        binding.seekGyroSens.setOnSeekBarChangeListener(simpleSeekListener { progress ->
            // 0..100 -> 0.50..1.50
            val sens = 0.5f + (progress / 100f)
            settings = settings.copy(gyroSensitivity = sens)
            saveAndApplySettings()
        })

        binding.switchInvertYaw.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(invertYaw = isChecked)
            saveAndApplySettings()
        }

        binding.switchInvertPitch.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(invertPitch = isChecked)
            saveAndApplySettings()
        }

        binding.btnCalibrateGyro.setOnClickListener {
            if (!headTracker.isSensorAvailable) {
                Toast.makeText(this, "No gyroscope sensor on this phone", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnCalibrateGyro.isEnabled = false
            binding.btnCalibrateGyro.text = "Calibrating… Keep phone still"
            headTracker.startCalibration { ok, yawBias, pitchBias, rollBias ->
                runOnUiThread {
                    binding.btnCalibrateGyro.isEnabled = true
                    binding.btnCalibrateGyro.text = "Calibrate Gyro (Keep Still)"
                    if (ok) {
                        settings = settings.copy(
                            gyroBiasYaw = yawBias,
                            gyroBiasPitch = pitchBias,
                            gyroBiasRoll = rollBias
                        )
                        saveAndApplySettings()
                        Toast.makeText(this, "Gyro calibrated & recentered!", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Calibration failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        binding.btnResetSettings.setOnClickListener {
            settings = VrSettings(vrMode = settings.vrMode)
            saveAndApplySettings()
            headTracker.recenter()
        }
    }

    private fun saveAndApplySettings() {
        prefs.saveSettings(settings)
        applySettingsToUiAndRenderer()
    }

    private fun applySettingsToUiAndRenderer() {
        renderer.settings = settings

        // Dedicated screen brightness (prevents auto-dimming inside dark VR headset)
        val lp = window.attributes
        val targetBrightness = settings.brightness.coerceIn(0.10f, 1.0f)
        if (kotlin.math.abs(lp.screenBrightness - targetBrightness) > 0.005f) {
            lp.screenBrightness = targetBrightness
            window.attributes = lp
        }

        headTracker.sensitivity = settings.gyroSensitivity
        headTracker.invertYaw = settings.invertYaw
        headTracker.invertPitch = settings.invertPitch
        headTracker.yawBiasRadPerSec = settings.gyroBiasYaw
        headTracker.pitchBiasRadPerSec = settings.gyroBiasPitch
        headTracker.rollBiasRadPerSec = settings.gyroBiasRoll

        binding.btnToggleVrMode.text = getString(
            if (settings.vrMode) R.string.vr_mode else R.string.flat_mode
        )
        binding.centerDivider.visibility =
            if (settings.vrMode && settings.showDivider) View.VISIBLE else View.GONE

        val gyroAvailable = headTracker.isSensorAvailable
        binding.txtTrackingBadge.text = when {
            !gyroAvailable -> "No Gyro"
            settings.headTracking -> "Gyro ON"
            else -> "Gyro OFF"
        }

        binding.txtBrightnessLabel.text = "Brightness: ${(settings.brightness * 100).roundToInt()}%"
        binding.seekBrightness.progress = ((settings.brightness - 0.10f) * 100f).roundToInt().coerceIn(0, 90)

        binding.txtScreenSizeLabel.text = "Screen Size: ${(settings.screenSize * 100).roundToInt()}%"
        binding.txtScreenZoomLabel.text = "Zoom In / Out: ${(settings.screenZoom * 100).roundToInt()}%"
        binding.txtIpdLabel.text = "Eye Separation (IPD): ${(settings.ipdOffset * 400).roundToInt()}%"
        binding.txtDistortionLabel.text = "Lens Distortion: ${(settings.distortion * 100).roundToInt()}%"

        binding.seekScreenSize.progress = ((settings.screenSize - 0.50f) * 100f).roundToInt().coerceIn(0, 150)
        binding.seekScreenZoom.progress = ((settings.screenZoom - 0.50f) * 100f).roundToInt().coerceIn(0, 150)
        binding.seekIpd.progress = (settings.ipdOffset * 200f + 50f).roundToInt().coerceIn(0, 100)
        binding.seekDistortion.progress = (settings.distortion * 100f).roundToInt().coerceIn(0, 60)

        if (binding.switchCurved.isChecked != settings.curvedScreen) {
            binding.switchCurved.isChecked = settings.curvedScreen
        }
        if (binding.switchHeadTracking.isChecked != settings.headTracking) {
            binding.switchHeadTracking.isChecked = settings.headTracking
        }
        if (binding.switchDivider.isChecked != settings.showDivider) {
            binding.switchDivider.isChecked = settings.showDivider
        }
        if (binding.switchSoftwareDecoder.isChecked != settings.softwareDecoder) {
            binding.switchSoftwareDecoder.isChecked = settings.softwareDecoder
        }
        if (binding.switchAutoHdr.isChecked != settings.autoHdrDisplay) {
            binding.switchAutoHdr.isChecked = settings.autoHdrDisplay
        }
        if (binding.switchHiResAudio.isChecked != settings.hiResAudio) {
            binding.switchHiResAudio.isChecked = settings.hiResAudio
        }
        binding.txtAudioBoostLabel.text = "Audio Gain / Boost: ${settings.audioBoostPercent}%"
        binding.seekAudioBoost.progress = (settings.audioBoostPercent - 50).coerceIn(0, 150)
        binding.txtGyroSensLabel.text = "Gyro Sensitivity: ${(settings.gyroSensitivity * 100).roundToInt()}%"
        binding.seekGyroSens.progress = ((settings.gyroSensitivity - 0.5f) * 100f).roundToInt().coerceIn(0, 100)
        if (binding.switchInvertYaw.isChecked != settings.invertYaw) {
            binding.switchInvertYaw.isChecked = settings.invertYaw
        }
        if (binding.switchInvertPitch.isChecked != settings.invertPitch) {
            binding.switchInvertPitch.isChecked = settings.invertPitch
        }
    }

    private fun reloadCurrentMediaWithDecoder() {
        val vlc = libVLC ?: return
        val mp = mediaPlayer ?: return
        try {
            val wasPlaying = mp.isPlaying
            val currentPos = mp.time.coerceAtLeast(0L)
            pendingResumeSeekMs = currentPos
            hasAppliedResumeSeek = false
            hasEnded = false

            mp.stop()
            try {
                contentPfd?.close()
            } catch (_: Exception) {
            }
            contentPfd = null

            val uri = Uri.parse(videoUriString)
            val media: Media = if (uri.scheme.equals("content", ignoreCase = true)) {
                val pfd = contentResolver.openFileDescriptor(uri, "r") ?: return
                contentPfd = pfd
                Media(vlc, pfd.fileDescriptor)
            } else {
                Media(vlc, uri)
            }

            media.setHWDecoderEnabled(!settings.softwareDecoder, false)
            mp.media = media
            media.release()
            mp.vlcVout.setWindowSize(lastViewportW, lastViewportH)
            mp.volume = if (isMuted) 0 else settings.audioBoostPercent
            if (wasPlaying || currentPos == 0L) {
                mp.play()
            }

            val modeLabel = if (settings.softwareDecoder) "Software decoder (all formats)" else "Hardware decoder + auto fallback"
            Toast.makeText(this, modeLabel, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.playback_error, Toast.LENGTH_SHORT).show()
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeAfterFocusGain = false
                mediaPlayer?.let { if (it.isPlaying) it.pause() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                resumeAfterFocusGain = mediaPlayer?.isPlaying == true
                mediaPlayer?.let { if (it.isPlaying) it.pause() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!isMuted) {
                    mediaPlayer?.volume = (settings.audioBoostPercent * 0.25f).roundToInt().coerceAtLeast(10)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (!isMuted) {
                    mediaPlayer?.volume = settings.audioBoostPercent
                }
                if (resumeAfterFocusGain) {
                    resumeAfterFocusGain = false
                    mediaPlayer?.play()
                }
            }
        }
    }

    private fun requestAudioFocus() {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .setWillPauseWhenDucked(false)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        hasAudioFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus && audioFocusRequest == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
        hasAudioFocus = false
    }

    private fun updatePlaybackProgress() {
        val mp = mediaPlayer ?: return
        val duration = mp.length.takeIf { it > 0L } ?: 0L
        val pos = mp.time.coerceAtLeast(0L)
        if (!isScrubbing) {
            binding.txtCurrentTime.text = formatTime(pos)
            binding.txtDuration.text = formatTime(duration)
            if (duration > 0L) {
                binding.seekBar.progress = ((pos * 1000L) / duration).toInt().coerceIn(0, 1000)
            }
        }
    }

    private fun toggleControls() {
        setControlsVisible(!controlsVisible)
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        binding.controlsOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            binding.settingsPanel.visibility = View.GONE
            mainHandler.removeCallbacks(hideControlsRunnable)
            hideSystemBars()
        } else {
            scheduleAutoHide()
        }
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(hideControlsRunnable)
        if (binding.settingsPanel.visibility != View.VISIBLE) {
            mainHandler.postDelayed(hideControlsRunnable, 4000L)
        }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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

    private fun queryDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                } ?: uri.lastPathSegment ?: "Video"
        } catch (_: Exception) {
            uri.lastPathSegment ?: "Video"
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) {
            String.format("%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }

    private fun simpleSeekListener(onChange: (Int) -> Unit) =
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
        binding.glSurfaceView.onResume()
        mainHandler.post(progressUpdateRunnable)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(progressUpdateRunnable)
        mainHandler.removeCallbacks(hideControlsRunnable)
        mediaPlayer?.let { mp ->
            if (!hasEnded) {
                val pos = mp.time.coerceAtLeast(0L)
                prefs.saveRecentVideo(videoUriString, videoTitle, pos)
            }
            if (mp.isPlaying) {
                mp.pause()
            }
        }
        headTracker.stop()
        binding.glSurfaceView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        abandonAudioFocus()
        mediaPlayer?.let { mp ->
            try {
                mp.stop()
                if (mp.vlcVout.areViewsAttached()) {
                    mp.vlcVout.detachViews()
                }
            } catch (_: Exception) {
                // Ignore teardown race
            }
            mp.release()
        }
        mediaPlayer = null
        libVLC?.release()
        libVLC = null
        binding.glSurfaceView.queueEvent { renderer.release() }
        try {
            contentPfd?.close()
        } catch (_: Exception) {
            // Ignore
        }
        contentPfd = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_VIDEO_URI = "extra_video_uri"
        const val EXTRA_VIDEO_TITLE = "extra_video_title"
        private const val SWIPE_NONE = 0
        private const val SWIPE_BRIGHTNESS = 1
        private const val SWIPE_VOLUME = 2
    }
}
