package com.vrcinema.player.gamemode

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.vrcinema.player.R
import com.vrcinema.player.databinding.ActivityGameModeBinding

class GameModeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGameModeBinding
    private lateinit var prefs: GameModePrefs
    private lateinit var discovery: ApolloHostDiscovery
    private lateinit var profile: GameStreamProfile

    private val discoveredByAddress = linkedMapOf<String, GameHost>()
    private var installedClients: List<InstalledStreamClient> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGameModeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = GameModePrefs(this)
        profile = prefs.loadProfile()

        discovery = ApolloHostDiscovery(
            context = this,
            onHostFound = { host ->
                discoveredByAddress[host.address] = host
                prefs.saveHost(host)
                renderHosts()
                binding.txtScanStatus.text = "Found ${discoveredByAddress.size} Apollo / Sunshine PC(s) on LAN."
            },
            onStatusChanged = { status ->
                binding.txtScanStatus.text = status
            }
        )

        bindControls()
        syncProfileUi()
    }

    override fun onResume() {
        super.onResume()
        syncFromArtemisPrefs()
        refreshHardwareAndClients()
        renderHosts()
    }

    private fun syncFromArtemisPrefs() {
        val artemisPrefs = getSharedPreferences("${packageName}_preferences", MODE_PRIVATE)
        val artemisRes = artemisPrefs.getString("list_resolution", null)
        val artemisFps = artemisPrefs.getString("list_fps", null)?.toIntOrNull()
        val artemisBitrateKbps = artemisPrefs.getInt("seekbar_bitrate_kbps", 0)
        val artemisFormat = artemisPrefs.getString("video_format", null)
        val codecName = when (artemisFormat) {
            "forceav1" -> "AV1"
            "forceh265" -> "HEVC"
            "neverh265" -> "H.264"
            else -> profile.codec
        }
        profile = profile.copy(
            resolution = if (!artemisRes.isNullOrBlank()) artemisRes else profile.resolution,
            fps = artemisFps ?: profile.fps,
            bitrateMbps = if (artemisBitrateKbps > 0) (artemisBitrateKbps / 1000).coerceIn(5, 150) else profile.bitrateMbps,
            codec = codecName
        )
        prefs.saveProfile(profile)
        syncProfileUi()
    }

    override fun onPause() {
        discovery.stopDiscovery()
        super.onPause()
    }

    override fun onDestroy() {
        discovery.release()
        super.onDestroy()
    }

    private fun refreshHardwareAndClients() {
        val pads = GameStreamBridge.getConnectedGamepadNames()
        binding.txtGamepadStatus.text = if (pads.isEmpty()) {
            "Controller: None detected (connect Bluetooth/USB gamepad)"
        } else {
            "Controller ready: ${pads.joinToString(", ")}"
        }

        binding.txtClientStatus.text = "Built-in Artemis engine ready (no separate app needed)"
        binding.btnLaunchArtemis.text = "Open Artemis PC Gaming"
        installedClients = GameStreamBridge.detectInstalledClients(this)
    }

    private fun bindControls() {
        binding.btnGameBack.setOnClickListener { finish() }

        binding.btnConnectionGuide.setOnClickListener {
            showConnectionGuideDialog()
        }

        binding.btnStartVrStream.setOnClickListener {
            showStreamUrlDialog(prefs.getLastStreamUrl(), "Custom VR Stream")
        }

        binding.btnScanLan.setOnClickListener {
            discoveredByAddress.clear()
            discovery.startDiscovery()
        }

        binding.btnAddHost.setOnClickListener {
            showAddHostDialog()
        }

        binding.btnLaunchArtemis.setOnClickListener {
            val lastHost = prefs.loadHosts().firstOrNull()?.address
            openEmbeddedArtemis(lastHost)
        }

        binding.btnGetApollo.setOnClickListener {
            GameStreamBridge.openExternalUrl(this, GameStreamBridge.APOLLO_RELEASES_URL)
        }

        binding.btnGetArtemis.setOnClickListener {
            GameStreamBridge.openExternalUrl(this, GameStreamBridge.ARTEMIS_RELEASES_URL)
        }

        binding.seekBitrate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val mbps = 5 + progress
                    profile = profile.copy(bitrateMbps = mbps)
                    // Sync straight to Artemis and clear metered override so metered Wi-Fi uses full bitrate
                    getSharedPreferences("${packageName}_preferences", MODE_PRIVATE).edit()
                        .putInt("seekbar_bitrate_kbps", mbps * 1000)
                        .remove("seekbar_metered_bitrate_kbps")
                        .apply()
                    saveAndSyncProfile()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.switchGameSbs.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(sbsStereo = isChecked)
            saveAndSyncProfile()
        }
        binding.switchGameCurved.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(curvedScreen = isChecked)
            getSharedPreferences("vr_cinema_prefs", MODE_PRIVATE).edit().putBoolean("curved_screen", isChecked).apply()
            saveAndSyncProfile()
        }
        binding.switchGameHeadTrack.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(headTracking = isChecked)
            getSharedPreferences("vr_cinema_prefs", MODE_PRIVATE).edit().putBoolean("head_tracking", isChecked).apply()
            saveAndSyncProfile()
        }
        binding.switchGameLowLatency.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(lowLatencyMode = isChecked)
            saveAndSyncProfile()
        }

        val vrPrefs = getSharedPreferences("vr_cinema_prefs", MODE_PRIVATE)
        binding.seekGameHubSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val size = 0.50f + p / 100f
                vrPrefs.edit().putFloat("screen_size", size).apply()
                profile = profile.copy(screenSize = size)
                binding.txtGameHubSizeLabel.text = "Screen Size: ${(size * 100).toInt()}%"
                prefs.saveProfile(profile)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        binding.seekGameHubZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val zoom = 0.50f + p / 100f
                vrPrefs.edit().putFloat("screen_zoom", zoom).apply()
                profile = profile.copy(screenZoom = zoom)
                binding.txtGameHubZoomLabel.text = "Zoom In / Out: ${(zoom * 100).toInt()}%"
                prefs.saveProfile(profile)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        binding.seekGameHubIpd.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ipd = (p - 50) / 200f
                vrPrefs.edit().putFloat("ipd_offset", ipd).apply()
                profile = profile.copy(ipdOffset = ipd)
                binding.txtGameHubIpdLabel.text = "Eye Separation (IPD): ${(ipd * 400).toInt()}%"
                prefs.saveProfile(profile)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        binding.seekGameHubDist.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dist = p / 100f
                vrPrefs.edit().putFloat("distortion", dist).apply()
                profile = profile.copy(distortion = dist)
                binding.txtGameHubDistLabel.text = "Lens Distortion: ${(dist * 100).toInt()}%"
                prefs.saveProfile(profile)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })
        binding.btnGameHubResetVr.setOnClickListener {
            vrPrefs.edit()
                .putFloat("screen_size", 1.00f)
                .putFloat("screen_zoom", 1.00f)
                .putFloat("ipd_offset", 0.00f)
                .putFloat("distortion", 0.15f)
                .putBoolean("head_tracking", true)
                .putBoolean("curved_screen", true)
                .putBoolean("show_divider", true)
                .apply()
            profile = profile.copy(
                screenSize = 1.00f,
                screenZoom = 1.00f,
                ipdOffset = 0.00f,
                distortion = 0.15f,
                headTracking = true,
                curvedScreen = true
            )
            saveAndSyncProfile()
            Toast.makeText(this, "VR screen reset to defaults", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveAndSyncProfile() {
        prefs.saveProfile(profile)
        syncProfileUi()
    }

    private fun syncProfileUi() {
        binding.txtGameProfileSummary.text =
            "${profile.resolution} • ${profile.fps} FPS • ${profile.bitrateMbps} Mbps • ${profile.codec}"
        binding.txtBitrateLabel.text = "Target Bitrate: ${profile.bitrateMbps} Mbps"
        binding.seekBitrate.progress = (profile.bitrateMbps - 5).coerceIn(0, 145)

        if (binding.switchGameSbs.isChecked != profile.sbsStereo) {
            binding.switchGameSbs.isChecked = profile.sbsStereo
        }
        if (binding.switchGameCurved.isChecked != profile.curvedScreen) {
            binding.switchGameCurved.isChecked = profile.curvedScreen
        }
        if (binding.switchGameHeadTrack.isChecked != profile.headTracking) {
            binding.switchGameHeadTrack.isChecked = profile.headTracking
        }
        if (binding.switchGameLowLatency.isChecked != profile.lowLatencyMode) {
            binding.switchGameLowLatency.isChecked = profile.lowLatencyMode
        }

        val vrPrefs = getSharedPreferences("vr_cinema_prefs", MODE_PRIVATE)
        val vrSize = vrPrefs.getFloat("screen_size", 1.00f).coerceIn(0.50f, 2.00f)
        val vrZoom = vrPrefs.getFloat("screen_zoom", 1.00f).coerceIn(0.50f, 2.00f)
        val vrIpd = vrPrefs.getFloat("ipd_offset", 0.00f).coerceIn(-0.25f, 0.25f)
        val vrDist = vrPrefs.getFloat("distortion", 0.15f).coerceIn(0.00f, 0.60f)
        binding.txtGameHubSizeLabel.text = "Screen Size: ${(vrSize * 100).toInt()}%"
        binding.seekGameHubSize.progress = ((vrSize - 0.50f) * 100f).toInt().coerceIn(0, 150)
        binding.txtGameHubZoomLabel.text = "Zoom In / Out: ${(vrZoom * 100).toInt()}%"
        binding.seekGameHubZoom.progress = ((vrZoom - 0.50f) * 100f).toInt().coerceIn(0, 150)
        binding.txtGameHubIpdLabel.text = "Eye Separation (IPD): ${(vrIpd * 400).toInt()}%"
        binding.seekGameHubIpd.progress = (vrIpd * 200f + 50f).toInt().coerceIn(0, 100)
        binding.txtGameHubDistLabel.text = "Lens Distortion: ${(vrDist * 100).toInt()}%"
        binding.seekGameHubDist.progress = (vrDist * 100f).toInt().coerceIn(0, 60)
    }

    private fun renderHosts() {
        val saved = prefs.loadHosts()
        val combined = linkedMapOf<String, GameHost>()
        for (h in saved) combined[h.address] = h
        for ((addr, live) in discoveredByAddress) combined[addr] = live

        binding.layoutHostList.removeAllViews()
        if (combined.isEmpty()) return

        val inflater = LayoutInflater.from(this)
        for (host in combined.values) {
            val view = inflater.inflate(R.layout.item_game_host, binding.layoutHostList, false)
            view.findViewById<TextView>(R.id.txtHostName).text = host.name
            val versionSuffix = if (host.version.isNotBlank()) " • v${host.version}" else ""
            view.findViewById<TextView>(R.id.txtHostMeta).text =
                "${host.address}:${host.httpPort} • ${host.serverType}$versionSuffix"
            view.findViewById<TextView>(R.id.txtHostStatus).text = when {
                host.isOnline && host.isPaired -> "Online • Paired"
                host.isOnline -> "Online"
                else -> "Saved"
            }

            view.setOnClickListener { showHostActionsDialog(host) }
            binding.layoutHostList.addView(view)
        }
    }

    private fun showAddHostDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val ipInput = EditText(this).apply {
            hint = "PC IP address (e.g. 192.168.1.50)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val streamInput = EditText(this).apply {
            hint = "Optional RTSP/SRT/UDP stream URL"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        container.addView(ipInput)
        container.addView(streamInput)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add Apollo / Sunshine PC Host")
            .setView(container)
            .setPositiveButton("Probe & Save") { _, _ ->
                val ip = ipInput.text?.toString()?.trim().orEmpty()
                val streamUrl = streamInput.text?.toString()?.trim().orEmpty()
                if (ip.isBlank()) {
                    Toast.makeText(this, "Enter a valid PC IP address", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                binding.txtScanStatus.text = "Probing $ip:47989…"
                discovery.probeHost(ip) { probed ->
                    val withStream = probed.copy(streamUrl = streamUrl)
                    discoveredByAddress[withStream.address] = withStream
                    prefs.saveHost(withStream)
                    renderHosts()
                    val statusMsg = if (withStream.isOnline) {
                        "Connected to ${withStream.name} (${withStream.serverType})"
                    } else {
                        "Saved $ip (host did not reply on port 47989)"
                    }
                    binding.txtScanStatus.text = statusMsg
                    Toast.makeText(this, statusMsg, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openEmbeddedArtemis(hostAddress: String?) {
        // Auto-configure Artemis Render Mode without overwriting bitrate/resolution chosen in Artemis Settings
        val artemisPrefs = getSharedPreferences("${packageName}_preferences", MODE_PRIVATE)
        val useVrSplit = binding.switchAutoVrSplit.isChecked
        val editor = artemisPrefs.edit()
            .putString("render_mode_list", if (useVrSplit) "3" else "0")
            .remove("seekbar_metered_bitrate_kbps")
        if (artemisPrefs.getInt("seekbar_bitrate_kbps", 0) <= 0) {
            editor.putInt("seekbar_bitrate_kbps", profile.bitrateMbps.coerceIn(5, 150) * 1000)
        }
        editor.apply()

        if (!hostAddress.isNullOrBlank()) {
            val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Apollo / Sunshine Host IP", hostAddress.trim()))
            val modeMsg = if (useVrSplit) "VR Headset Split ON • Copied $hostAddress" else "Copied host IP: $hostAddress"
            Toast.makeText(this, modeMsg, Toast.LENGTH_SHORT).show()
        } else if (useVrSplit) {
            Toast.makeText(this, "VR Headset Split Mode ON", Toast.LENGTH_SHORT).show()
        }
        startActivity(Intent(this, com.limelight.PcView::class.java))
    }

    private fun showConnectionGuideDialog() {
        val message = """
            SUPPORTED HOSTS (ALL WORK BUILT-IN)
            • Sunshine (Windows / Linux / macOS)
            • Apollo (Windows — adds Virtual Display)
            • Moonshine & Moonlight-compatible hosts
            • No separate Artemis Android app needed.

            1. PAIR YOUR PC
            • Install Sunshine, Apollo, or Moonshine on your PC.
            • Connect PC via Ethernet & phone via 5 GHz Wi-Fi.
            • Tap "Scan LAN" or "+ IP", then "Open Artemis PC Gaming".
            • Open https://<PC-IP>:47990 in a browser and enter the PIN.

            2. FIX COMMON CONNECTION ERRORS
            • Error 403 (Permission Denied): In Apollo Web UI → PIN → Paired Devices, enable Launch Apps & Input permissions.
            • RTSP Handshake (Error -1): Allow these firewall ports on your PC:
              TCP: 47984, 47989, 47990, 48010
              UDP: 47998, 47999, 48000, 48002, 48010
            • PC not found on LAN: Add the PC's local IP manually with "+ IP".

            3. FIX PIXELATION & LOW RESOLUTION
            • Set Bitrate to 40–80 Mbps on 5 GHz Wi-Fi (note: HUD shows both MB/s and Mbps — 2.5 MB/s = 20 Mbps).
            • Choose HEVC codec in Artemis Settings for steady CBR-style clarity on NVIDIA RTX, AMD, and Intel GPUs.
            • For 1440p on Sunshine/Moonshine: set the host's active monitor to 1440p. On Apollo (Windows), enable Virtual Display to auto-match your phone's requested resolution.
            • Enable Performance Overlay in Artemis Settings to confirm the real decoded resolution and live Mbps during motion.
            • In VR lenses, increase Zoom slightly via the floating "VR Setup" pill so the screen uses more of your phone's pixels.
        """.trimIndent()

        MaterialAlertDialogBuilder(this)
            .setTitle("How to Connect & Optimize VR Streaming")
            .setMessage(message)
            .setPositiveButton("Got It", null)
            .show()
    }

    private fun showHostActionsDialog(host: GameHost) {
        val options = mutableListOf<String>()
        options.add("Play via Built-In Artemis (copies ${host.address})")
        options.add("Open Apollo/Sunshine Web UI (PIN & setup: :47990)")
        options.add("Open custom RTSP / SRT / UDP URL (OBS/FFmpeg)")
        options.add("Re-probe PC (/serverinfo)")
        options.add("Remove host")

        val subtitle = when {
            host.isOnline && host.isPaired -> "Online • Paired. Tap Play via Built-In Artemis."
            host.isOnline -> "Online • Not paired yet. Open Built-In Artemis and enter the 4-digit PIN in https://${host.address}:47990."
            else -> "Host offline or port ${host.httpPort} blocked by firewall."
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("${host.name} (${host.address})")
            .setMessage(subtitle)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> openEmbeddedArtemis(host.address)
                    1 -> {
                        GameStreamBridge.openExternalUrl(this, "https://${host.address}:47990")
                    }
                    2 -> {
                        // Never auto-fill a dead rtsp://<ip>:8554/game URL for Apollo/Sunshine hosts
                        showStreamUrlDialog(host.streamUrl, host.name)
                    }
                    3 -> {
                        binding.txtScanStatus.text = "Probing ${host.address}:${host.httpPort}…"
                        discovery.probeHost(host.address, host.httpPort, host.name) { probed ->
                            val updated = probed.copy(streamUrl = host.streamUrl)
                            discoveredByAddress[updated.address] = updated
                            prefs.saveHost(updated)
                            renderHosts()
                            binding.txtScanStatus.text = if (updated.isOnline) {
                                "${updated.name} is ONLINE"
                            } else {
                                "${updated.name} is offline or port ${host.httpPort} blocked"
                            }
                        }
                    }
                    4 -> {
                        discoveredByAddress.remove(host.address)
                        prefs.removeHost(host.address)
                        renderHosts()
                    }
                }
            }
            .show()
    }

    private fun showStreamUrlDialog(prefill: String, title: String) {
        val input = EditText(this).apply {
            hint = "rtsp://PC_IP:8554/stream  (OBS / FFmpeg only)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefill)
            setPadding(48, 32, 48, 24)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Custom VR Stream URL (Not Apollo/Sunshine)")
            .setMessage("Apollo (Windows) and Sunshine (Linux) use the encrypted Moonlight protocol and do NOT serve port 8554 — use Artemis/Moonlight for them.\n\nUse this built-in VR viewer for direct OBS/FFmpeg streams: rtsp://, srt://, udp://, tcp://, http://, https://")
            .setView(input)
            .setPositiveButton("Launch VR") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                val ok = url.startsWith("rtsp://", true) ||
                    url.startsWith("srt://", true) ||
                    url.startsWith("udp://", true) ||
                    url.startsWith("tcp://", true) ||
                    url.startsWith("http://", true) ||
                    url.startsWith("https://", true) ||
                    url.startsWith("rtmp://", true)
                if (!ok) {
                    Toast.makeText(this, "Enter a valid stream URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                prefs.saveLastStreamUrl(url)
                startActivity(
                    Intent(this, VrGameStreamActivity::class.java).apply {
                        putExtra(VrGameStreamActivity.EXTRA_STREAM_URL, url)
                        putExtra(VrGameStreamActivity.EXTRA_STREAM_TITLE, title)
                    }
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
