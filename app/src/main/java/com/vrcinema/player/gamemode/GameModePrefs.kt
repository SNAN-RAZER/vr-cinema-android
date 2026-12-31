package com.vrcinema.player.gamemode

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class GameHost(
    val id: String,
    val name: String,
    val address: String,
    val httpPort: Int = 47989,
    val httpsPort: Int = 47984,
    val serverType: String = "Apollo / Sunshine",
    val version: String = "",
    val streamUrl: String = "",
    val isOnline: Boolean = false,
    val isPaired: Boolean = false
)

data class GameStreamProfile(
    val resolution: String = "1920x1080",
    val fps: Int = 60,
    val bitrateMbps: Int = 25,
    val codec: String = "HEVC",
    val sbsStereo: Boolean = false,
    val curvedScreen: Boolean = false,
    val headTracking: Boolean = false,
    val lowLatencyMode: Boolean = true,
    val screenSize: Float = 1.00f,
    val screenZoom: Float = 1.00f,
    val brightness: Float = 0.95f,
    val distortion: Float = 0.14f,
    val ipdOffset: Float = 0.0f
)

class GameModePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("vr_game_mode_prefs", Context.MODE_PRIVATE)

    fun loadProfile(): GameStreamProfile {
        return GameStreamProfile(
            resolution = prefs.getString(KEY_RES, "1920x1080") ?: "1920x1080",
            fps = prefs.getInt(KEY_FPS, 60),
            bitrateMbps = prefs.getInt(KEY_BITRATE, 25).coerceIn(5, 150),
            codec = prefs.getString(KEY_CODEC, "HEVC") ?: "HEVC",
            sbsStereo = prefs.getBoolean(KEY_SBS, false),
            curvedScreen = prefs.getBoolean(KEY_CURVED, false),
            headTracking = prefs.getBoolean(KEY_HEAD_TRACK, false),
            lowLatencyMode = prefs.getBoolean(KEY_LOW_LAT, true),
            screenSize = prefs.getFloat(KEY_SCREEN_SIZE, 1.00f).coerceIn(0.5f, 2.0f),
            screenZoom = prefs.getFloat(KEY_SCREEN_ZOOM, 1.00f).coerceIn(0.5f, 2.0f),
            brightness = prefs.getFloat(KEY_BRIGHTNESS, 0.95f).coerceIn(0.1f, 1.0f),
            distortion = prefs.getFloat(KEY_DISTORTION, 0.14f).coerceIn(0.0f, 0.6f),
            ipdOffset = prefs.getFloat(KEY_IPD, 0.0f).coerceIn(-0.25f, 0.25f)
        )
    }

    fun saveProfile(profile: GameStreamProfile) {
        prefs.edit()
            .putString(KEY_RES, profile.resolution)
            .putInt(KEY_FPS, profile.fps)
            .putInt(KEY_BITRATE, profile.bitrateMbps)
            .putString(KEY_CODEC, profile.codec)
            .putBoolean(KEY_SBS, profile.sbsStereo)
            .putBoolean(KEY_CURVED, profile.curvedScreen)
            .putBoolean(KEY_HEAD_TRACK, profile.headTracking)
            .putBoolean(KEY_LOW_LAT, profile.lowLatencyMode)
            .putFloat(KEY_SCREEN_SIZE, profile.screenSize)
            .putFloat(KEY_SCREEN_ZOOM, profile.screenZoom)
            .putFloat(KEY_BRIGHTNESS, profile.brightness)
            .putFloat(KEY_DISTORTION, profile.distortion)
            .putFloat(KEY_IPD, profile.ipdOffset)
            .apply()
    }

    fun loadHosts(): List<GameHost> {
        val raw = prefs.getString(KEY_HOSTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val address = o.optString("address", "")
                    if (address.isBlank()) continue
                    add(
                        GameHost(
                            id = o.optString("id", address),
                            name = o.optString("name", address),
                            address = address,
                            httpPort = o.optInt("httpPort", 47989),
                            httpsPort = o.optInt("httpsPort", 47984),
                            serverType = o.optString("serverType", "Apollo / Sunshine"),
                            version = o.optString("version", ""),
                            streamUrl = o.optString("streamUrl", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveHost(host: GameHost) {
        val current = loadHosts().filterNot { it.address == host.address }.toMutableList()
        current.add(0, host)
        persistHosts(current.take(MAX_HOSTS))
    }

    fun removeHost(address: String) {
        persistHosts(loadHosts().filterNot { it.address == address })
    }

    private fun persistHosts(hosts: List<GameHost>) {
        val arr = JSONArray()
        for (h in hosts) {
            arr.put(
                JSONObject()
                    .put("id", h.id)
                    .put("name", h.name)
                    .put("address", h.address)
                    .put("httpPort", h.httpPort)
                    .put("httpsPort", h.httpsPort)
                    .put("serverType", h.serverType)
                    .put("version", h.version)
                    .put("streamUrl", h.streamUrl)
            )
        }
        prefs.edit().putString(KEY_HOSTS, arr.toString()).apply()
    }

    fun getLastStreamUrl(): String = prefs.getString(KEY_LAST_STREAM_URL, "") ?: ""

    fun saveLastStreamUrl(url: String) {
        prefs.edit().putString(KEY_LAST_STREAM_URL, url).apply()
    }

    companion object {
        private const val KEY_RES = "gm_res"
        private const val KEY_FPS = "gm_fps"
        private const val KEY_BITRATE = "gm_bitrate"
        private const val KEY_CODEC = "gm_codec"
        private const val KEY_SBS = "gm_sbs"
        private const val KEY_CURVED = "gm_curved"
        private const val KEY_HEAD_TRACK = "gm_head_track"
        private const val KEY_LOW_LAT = "gm_low_lat"
        private const val KEY_SCREEN_SIZE = "gm_screen_size"
        private const val KEY_SCREEN_ZOOM = "gm_screen_zoom"
        private const val KEY_BRIGHTNESS = "gm_brightness"
        private const val KEY_DISTORTION = "gm_distortion"
        private const val KEY_IPD = "gm_ipd"
        private const val KEY_HOSTS = "gm_hosts"
        private const val KEY_LAST_STREAM_URL = "gm_last_stream_url"
        private const val MAX_HOSTS = 12
    }
}
