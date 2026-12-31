package com.vrcinema.player.gamemode

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.InputDevice

data class InstalledStreamClient(
    val packageName: String,
    val label: String,
    val isArtemis: Boolean
)

/**
 * Helper for detecting installed Artemis / Moonlight clients,
 * launching them with clipboard IP handoff, and listing connected gamepads.
 */
object GameStreamBridge {
    const val APOLLO_RELEASES_URL = "https://github.com/ClassicOldSong/Apollo/releases"
    const val ARTEMIS_RELEASES_URL = "https://github.com/ClassicOldSong/moonlight-android/releases"

    private val KNOWN_CLIENTS = listOf(
        Triple("com.limelight.noir", "Artemis (Apollo Client)", true),
        Triple("com.limelight.root.noir", "Artemis Root", true),
        Triple("com.limelight.noirdebug", "Artemis Debug", true),
        Triple("com.limelight", "Moonlight", false),
        Triple("com.limelight.root", "Moonlight Root", false)
    )

    fun detectInstalledClients(context: Context): List<InstalledStreamClient> {
        val pm = context.packageManager
        return KNOWN_CLIENTS.mapNotNull { (pkg, label, isArtemis) ->
            try {
                pm.getPackageInfo(pkg, 0)
                InstalledStreamClient(pkg, label, isArtemis)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
    }

    fun launchClient(context: Context, client: InstalledStreamClient, hostAddress: String?): Boolean {
        if (!hostAddress.isNullOrBlank()) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Apollo Host IP", hostAddress.trim()))
        }
        val intent = context.packageManager.getLaunchIntentForPackage(client.packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }

    fun openExternalUrl(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun getConnectedGamepadNames(): List<String> {
        val names = mutableListOf<String>()
        for (id in InputDevice.getDeviceIds()) {
            val dev = InputDevice.getDevice(id) ?: continue
            val sources = dev.sources
            val isGamepad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (isGamepad && !dev.isVirtual) {
                names.add(dev.name ?: "Controller")
            }
        }
        return names.distinct()
    }
}
