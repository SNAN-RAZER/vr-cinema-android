package com.vrcinema.player

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.vrcinema.player.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: VrPreferences

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some providers don't grant persistable permission; temporary grant still works.
            }
            val title = queryDisplayName(uri)
            prefs.saveRecentVideo(uri.toString(), title, 0L)
            launchPlayer(uri.toString(), title)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = VrPreferences(this)
        bindDefaultToggles()
        bindButtons()
    }

    override fun onResume() {
        super.onResume()
        syncDefaultToggles()
        renderRecentVideos()
    }

    private fun bindButtons() {
        binding.btnOpenVideo.setOnClickListener {
            // Accept */* so formats Android mislabels (MKV, AVI, FLV, RMVB, VOB, TS) are never greyed out
            openDocumentLauncher.launch(arrayOf("*/*"))
        }

        binding.btnOpenUrl.setOnClickListener {
            showUrlDialog()
        }

        binding.cardGameMode.setOnClickListener {
            startActivity(Intent(this, com.vrcinema.player.gamemode.GameModeActivity::class.java))
        }

        binding.btnClearHistory.setOnClickListener {
            prefs.clearRecentVideos()
            renderRecentVideos()
        }
    }

    private fun bindDefaultToggles() {
        syncDefaultToggles()

        binding.switchDefaultVrMode.setOnCheckedChangeListener { _, isChecked ->
            prefs.saveSettings(prefs.loadSettings().copy(vrMode = isChecked))
        }
        binding.switchDefaultCurved.setOnCheckedChangeListener { _, isChecked ->
            prefs.saveSettings(prefs.loadSettings().copy(curvedScreen = isChecked))
        }
        binding.switchDefaultHeadTracking.setOnCheckedChangeListener { _, isChecked ->
            prefs.saveSettings(prefs.loadSettings().copy(headTracking = isChecked))
        }
    }

    private fun syncDefaultToggles() {
        val settings = prefs.loadSettings()
        binding.switchDefaultVrMode.isChecked = settings.vrMode
        binding.switchDefaultCurved.isChecked = settings.curvedScreen
        binding.switchDefaultHeadTracking.isChecked = settings.headTracking
    }

    private fun showUrlDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.enter_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(48, 32, 48, 24)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.enter_url_title)
            .setView(input)
            .setPositiveButton(R.string.play) { _, _ ->
                val rawUrl = input.text?.toString()?.trim().orEmpty()
                val supportedScheme = rawUrl.startsWith("http://", ignoreCase = true) ||
                    rawUrl.startsWith("https://", ignoreCase = true) ||
                    rawUrl.startsWith("rtsp://", ignoreCase = true) ||
                    rawUrl.startsWith("rtmp://", ignoreCase = true) ||
                    rawUrl.startsWith("mms://", ignoreCase = true)
                if (supportedScheme) {
                    val title = Uri.parse(rawUrl).lastPathSegment?.takeIf { it.isNotBlank() } ?: rawUrl
                    prefs.saveRecentVideo(rawUrl, title, 0L)
                    launchPlayer(rawUrl, title)
                } else {
                    Toast.makeText(this, R.string.invalid_url, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renderRecentVideos() {
        val recents = prefs.getRecentVideos()
        binding.layoutRecentList.removeAllViews()

        if (recents.isEmpty()) {
            binding.txtNoRecent.visibility = View.VISIBLE
            binding.btnClearHistory.visibility = View.GONE
            return
        }

        binding.txtNoRecent.visibility = View.GONE
        binding.btnClearHistory.visibility = View.VISIBLE

        val inflater = LayoutInflater.from(this)
        for (item in recents) {
            val card = inflater.inflate(R.layout.item_recent_video, binding.layoutRecentList, false)
            card.findViewById<TextView>(R.id.txtVideoTitle).text = item.title
            val resumeText = if (item.lastPositionMs > 2000L) {
                "Resume at ${formatTime(item.lastPositionMs)}"
            } else {
                "Ready to play in VR"
            }
            card.findViewById<TextView>(R.id.txtVideoSubtitle).text = resumeText
            card.setOnClickListener {
                launchPlayer(item.uri, item.title)
            }
            binding.layoutRecentList.addView(card)
        }
    }

    private fun launchPlayer(uri: String, title: String) {
        val intent = Intent(this, VrPlayerActivity::class.java).apply {
            putExtra(VrPlayerActivity.EXTRA_VIDEO_URI, uri)
            putExtra(VrPlayerActivity.EXTRA_VIDEO_TITLE, title)
        }
        startActivity(intent)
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
}
