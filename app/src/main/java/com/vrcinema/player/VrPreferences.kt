package com.vrcinema.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class VrSettings(
    val vrMode: Boolean = true,
    val curvedScreen: Boolean = true,
    val headTracking: Boolean = true,
    val showDivider: Boolean = true,
    val softwareDecoder: Boolean = false,
    val hiResAudio: Boolean = true,
    val autoHdrDisplay: Boolean = true,
    val audioBoostPercent: Int = 100,  // 50 .. 200 (LibVLC gain)
    val screenSize: Float = 1.00f,     // 0.5f .. 2.0f
    val screenZoom: Float = 1.00f,     // 0.5f .. 2.0f (distance zoom: <1 farther, >1 closer)
    val brightness: Float = 0.95f,     // 0.1f .. 1.0f
    val ipdOffset: Float = 0.0f,       // -0.25f .. 0.25f
    val distortion: Float = 0.15f,     // 0.0f .. 0.60f
    val gyroSensitivity: Float = 1.0f, // 0.5f .. 1.5f
    val invertYaw: Boolean = false,
    val invertPitch: Boolean = false,
    val gyroBiasYaw: Float = 0f,
    val gyroBiasPitch: Float = 0f,
    val gyroBiasRoll: Float = 0f
)

data class RecentVideo(
    val uri: String,
    val title: String,
    val lastPositionMs: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis()
)

class VrPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("vr_cinema_prefs", Context.MODE_PRIVATE)

    fun loadSettings(): VrSettings {
        return VrSettings(
            vrMode = prefs.getBoolean(KEY_VR_MODE, true),
            curvedScreen = prefs.getBoolean(KEY_CURVED, true),
            headTracking = prefs.getBoolean(KEY_HEAD_TRACKING, true),
            showDivider = prefs.getBoolean(KEY_DIVIDER, true),
            softwareDecoder = prefs.getBoolean(KEY_SW_DECODER, false),
            hiResAudio = prefs.getBoolean(KEY_HIRES_AUDIO, true),
            autoHdrDisplay = prefs.getBoolean(KEY_AUTO_HDR, true),
            audioBoostPercent = prefs.getInt(KEY_AUDIO_BOOST, 100).coerceIn(50, 200),
            screenSize = prefs.getFloat(KEY_SCREEN_SIZE, 1.00f).coerceIn(0.5f, 2.0f),
            screenZoom = prefs.getFloat(KEY_SCREEN_ZOOM, 1.00f).coerceIn(0.5f, 2.0f),
            brightness = prefs.getFloat(KEY_BRIGHTNESS, 0.95f).coerceIn(0.1f, 1.0f),
            ipdOffset = prefs.getFloat(KEY_IPD, 0.0f).coerceIn(-0.25f, 0.25f),
            distortion = prefs.getFloat(KEY_DISTORTION, 0.15f).coerceIn(0.0f, 0.60f),
            gyroSensitivity = prefs.getFloat(KEY_GYRO_SENS, 1.0f).coerceIn(0.5f, 1.5f),
            invertYaw = prefs.getBoolean(KEY_INVERT_YAW, false),
            invertPitch = prefs.getBoolean(KEY_INVERT_PITCH, false),
            gyroBiasYaw = prefs.getFloat(KEY_BIAS_YAW, 0f),
            gyroBiasPitch = prefs.getFloat(KEY_BIAS_PITCH, 0f),
            gyroBiasRoll = prefs.getFloat(KEY_BIAS_ROLL, 0f)
        )
    }

    fun saveSettings(settings: VrSettings) {
        prefs.edit()
            .putBoolean(KEY_VR_MODE, settings.vrMode)
            .putBoolean(KEY_CURVED, settings.curvedScreen)
            .putBoolean(KEY_HEAD_TRACKING, settings.headTracking)
            .putBoolean(KEY_DIVIDER, settings.showDivider)
            .putBoolean(KEY_SW_DECODER, settings.softwareDecoder)
            .putBoolean(KEY_HIRES_AUDIO, settings.hiResAudio)
            .putBoolean(KEY_AUTO_HDR, settings.autoHdrDisplay)
            .putInt(KEY_AUDIO_BOOST, settings.audioBoostPercent)
            .putFloat(KEY_SCREEN_SIZE, settings.screenSize)
            .putFloat(KEY_SCREEN_ZOOM, settings.screenZoom)
            .putFloat(KEY_BRIGHTNESS, settings.brightness)
            .putFloat(KEY_IPD, settings.ipdOffset)
            .putFloat(KEY_DISTORTION, settings.distortion)
            .putFloat(KEY_GYRO_SENS, settings.gyroSensitivity)
            .putBoolean(KEY_INVERT_YAW, settings.invertYaw)
            .putBoolean(KEY_INVERT_PITCH, settings.invertPitch)
            .putFloat(KEY_BIAS_YAW, settings.gyroBiasYaw)
            .putFloat(KEY_BIAS_PITCH, settings.gyroBiasPitch)
            .putFloat(KEY_BIAS_ROLL, settings.gyroBiasRoll)
            .apply()
    }

    fun getRecentVideos(): List<RecentVideo> {
        val raw = prefs.getString(KEY_RECENTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val uri = obj.optString("uri", "")
                    if (uri.isNotEmpty()) {
                        add(
                            RecentVideo(
                                uri = uri,
                                title = obj.optString("title", "Video"),
                                lastPositionMs = obj.optLong("pos", 0L),
                                timestampMs = obj.optLong("ts", 0L)
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveRecentVideo(uri: String, title: String, positionMs: Long = 0L) {
        val current = getRecentVideos().filterNot { it.uri == uri }.toMutableList()
        current.add(0, RecentVideo(uri = uri, title = title, lastPositionMs = positionMs))
        val trimmed = current.take(MAX_RECENTS)
        val arr = JSONArray()
        for (item in trimmed) {
            arr.put(
                JSONObject()
                    .put("uri", item.uri)
                    .put("title", item.title)
                    .put("pos", item.lastPositionMs)
                    .put("ts", item.timestampMs)
            )
        }
        prefs.edit().putString(KEY_RECENTS, arr.toString()).apply()
    }

    fun getLastPosition(uri: String): Long {
        return getRecentVideos().firstOrNull { it.uri == uri }?.lastPositionMs ?: 0L
    }

    fun clearRecentVideos() {
        prefs.edit().remove(KEY_RECENTS).apply()
    }

    companion object {
        private const val KEY_VR_MODE = "vr_mode"
        private const val KEY_CURVED = "curved_screen"
        private const val KEY_HEAD_TRACKING = "head_tracking"
        private const val KEY_DIVIDER = "show_divider"
        private const val KEY_SW_DECODER = "software_decoder"
        private const val KEY_HIRES_AUDIO = "hires_audio"
        private const val KEY_AUTO_HDR = "auto_hdr_display"
        private const val KEY_AUDIO_BOOST = "audio_boost_percent"
        private const val KEY_SCREEN_SIZE = "screen_size"
        private const val KEY_SCREEN_ZOOM = "screen_zoom"
        private const val KEY_BRIGHTNESS = "brightness"
        private const val KEY_IPD = "ipd_offset"
        private const val KEY_DISTORTION = "distortion"
        private const val KEY_GYRO_SENS = "gyro_sensitivity"
        private const val KEY_INVERT_YAW = "invert_yaw"
        private const val KEY_INVERT_PITCH = "invert_pitch"
        private const val KEY_BIAS_YAW = "gyro_bias_yaw"
        private const val KEY_BIAS_PITCH = "gyro_bias_pitch"
        private const val KEY_BIAS_ROLL = "gyro_bias_roll"
        private const val KEY_RECENTS = "recent_videos"
        private const val MAX_RECENTS = 12
    }
}
