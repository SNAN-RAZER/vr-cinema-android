package com.vrcinema.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.Display
import android.view.WindowManager

data class HardwareCapabilities(
    val supportsHdr: Boolean,
    val hdrLabels: List<String>,
    val supportsWideColor: Boolean,
    val maxRefreshRateHz: Int,
    val outputSampleRateHz: Int,
    val hasHiResAudioDevice: Boolean,
    val audioDeviceLabel: String,
    val supportsSpatialAudio: Boolean
) {
    fun toSummaryBadge(): String {
        val parts = mutableListOf<String>()
        if (supportsHdr) {
            parts.add(if (hdrLabels.isNotEmpty()) hdrLabels.first() else "HDR")
        } else if (supportsWideColor) {
            parts.add("WCG")
        } else {
            parts.add("SDR")
        }
        if (maxRefreshRateHz > 60) {
            parts.add("${maxRefreshRateHz}Hz")
        }
        val khz = outputSampleRateHz / 1000
        parts.add(if (hasHiResAudioDevice || outputSampleRateHz >= 48000) "Hi-Res ${khz}kHz" else "${khz}kHz")
        if (supportsSpatialAudio) parts.add("Spatial")
        return parts.joinToString(" • ")
    }
}

/**
 * Detects display (HDR / Wide Color / high refresh rate) and audio (Hi-Res DAC / Spatial / sample rate)
 * capabilities and applies optimal window settings when the device supports them.
 */
object DisplayAudioOptimizer {

    @Suppress("DEPRECATION")
    fun detectCapabilities(activity: Activity): HardwareCapabilities {
        val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        }

        val hdrLabels = mutableListOf<String>()
        var supportsHdr = false
        if (display != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val types = display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            for (t in types) {
                when (t) {
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> hdrLabels.add("Dolby Vision")
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> hdrLabels.add("HDR10+")
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> hdrLabels.add("HDR10")
                    Display.HdrCapabilities.HDR_TYPE_HLG -> hdrLabels.add("HLG")
                }
            }
            supportsHdr = hdrLabels.isNotEmpty() || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && display.isHdr)
        }

        val supportsWideColor = display != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            display.isWideColorGamut

        val maxRefreshHz = display?.supportedModes?.maxOfOrNull { it.refreshRate }?.toInt() ?: 60

        val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sampleRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull() ?: 48000

        var hasHiResDevice = false
        var deviceLabel = "Speakers"
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (dev in outputs) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> {
                    hasHiResDevice = true
                    deviceLabel = "USB DAC"
                }
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> {
                    if (!hasHiResDevice) deviceLabel = "Wired Headphones"
                    if (dev.sampleRates.any { it >= 48000 }) hasHiResDevice = true
                }
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> {
                    if (!hasHiResDevice) deviceLabel = "Bluetooth Audio"
                }
            }
        }

        val supportsSpatial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                audioManager.spatializer.isAvailable && audioManager.spatializer.isEnabled
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        return HardwareCapabilities(
            supportsHdr = supportsHdr,
            hdrLabels = hdrLabels.distinct(),
            supportsWideColor = supportsWideColor,
            maxRefreshRateHz = maxRefreshHz,
            outputSampleRateHz = sampleRate,
            hasHiResAudioDevice = hasHiResDevice,
            audioDeviceLabel = deviceLabel,
            supportsSpatialAudio = supportsSpatial
        )
    }

    /**
     * Enables HDR / Wide Color Gamut and highest supported refresh rate on AMOLED/HDR screens.
     */
    @Suppress("DEPRECATION")
    fun applyOptimalDisplayMode(
        activity: Activity,
        caps: HardwareCapabilities,
        enableHdrAndHighRefresh: Boolean
    ) {
        val window = activity.window ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = when {
                enableHdrAndHighRefresh && caps.supportsHdr -> ActivityInfo.COLOR_MODE_HDR
                enableHdrAndHighRefresh && caps.supportsWideColor -> ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
                else -> ActivityInfo.COLOR_MODE_DEFAULT
            }
        }

        val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        }

        val lp = window.attributes
        if (enableHdrAndHighRefresh && display != null) {
            val currentMode = display.mode
            val bestMode = display.supportedModes
                .filter { it.physicalWidth == currentMode.physicalWidth && it.physicalHeight == currentMode.physicalHeight }
                .maxByOrNull { it.refreshRate }
            if (bestMode != null && bestMode.modeId != lp.preferredDisplayModeId) {
                lp.preferredDisplayModeId = bestMode.modeId
                window.attributes = lp
            }
        } else if (lp.preferredDisplayModeId != 0) {
            lp.preferredDisplayModeId = 0
            window.attributes = lp
        }
    }
}
