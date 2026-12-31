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
        refreshHardwareAndClients()
        renderHosts()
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

        installedClients = GameStreamBridge.detectInstalledClients(this)
        if (installedClients.isEmpty()) {
            binding.txtClientStatus.text = "Artemis / Moonlight not installed (tap Download below for native 120Hz)"
            binding.btnLaunchArtemis.text = "Get Artemis"
        } else {
            val primary = installedClients.first()
            binding.txtClientStatus.text = "Detected client: ${primary.label}"
            binding.btnLaunchArtemis.text = if (primary.isArtemis) "Launch Artemis" else "Launch Moonlight"
        }
    }

    private fun bindControls() {
        binding.btnGameBack.setOnClickListener { finish() }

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
            val firstClient = installedClients.firstOrNull()
            if (firstClient == null) {
                GameStreamBridge.openExternalUrl(this, GameStreamBridge.ARTEMIS_RELEASES_URL)
                return@setOnClickListener
            }
            val lastHost = prefs.loadHosts().firstOrNull()?.address
            val launched = GameStreamBridge.launchClient(this, firstClient, lastHost)
            if (launched && !lastHost.isNullOrBlank()) {
                Toast.makeText(this, "Copied host IP: $lastHost", Toast.LENGTH_SHORT).show()
            } else if (!launched) {
                Toast.makeText(this, "Could not open ${firstClient.label}", Toast.LENGTH_SHORT).show()
            }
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
                    profile = profile.copy(bitrateMbps = 5 + progress)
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
            saveAndSyncProfile()
        }
        binding.switchGameHeadTrack.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(headTracking = isChecked)
            saveAndSyncProfile()
        }
        binding.switchGameLowLatency.setOnCheckedChangeListener { _, isChecked ->
            profile = profile.copy(lowLatencyMode = isChecked)
            saveAndSyncProfile()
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

    private fun showHostActionsDialog(host: GameHost) {
        val options = mutableListOf<String>()
        val client = installedClients.firstOrNull()
        options.add(
            if (client != null) "Connect with ${client.label} (copies ${host.address})"
            else "Install Artemis Client (required for Apollo/Sunshine)"
        )
        options.add("Open Apollo/Sunshine Web UI (PIN & setup: :47990)")
        options.add("Open custom RTSP / SRT / UDP URL (OBS/FFmpeg)")
        options.add("Re-probe PC (/serverinfo)")
        options.add("Remove host")

        val subtitle = when {
            host.isOnline && host.isPaired -> "Online • Paired. Ready to stream in Artemis / Moonlight."
            host.isOnline -> "Online • Not paired yet. Connect in Artemis and enter the 4-digit PIN in the Web UI (https://${host.address}:47990)."
            else -> "Host offline or port ${host.httpPort} blocked by firewall."
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("${host.name} (${host.address})")
            .setMessage(subtitle)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        if (client != null) {
                            GameStreamBridge.launchClient(this, client, host.address)
                            Toast.makeText(this, "Copied ${host.address} — select host in ${client.label}", Toast.LENGTH_LONG).show()
                        } else {
                            GameStreamBridge.openExternalUrl(this, GameStreamBridge.ARTEMIS_RELEASES_URL)
                        }
                    }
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
