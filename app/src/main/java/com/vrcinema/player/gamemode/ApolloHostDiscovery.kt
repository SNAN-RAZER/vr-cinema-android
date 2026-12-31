package com.vrcinema.player.gamemode

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import org.w3c.dom.Document
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Discovers Apollo / Sunshine / GameStream PC hosts on the local network using
 * Android NSD (_nvstream._tcp.) and probes their /serverinfo HTTP endpoint.
 */
class ApolloHostDiscovery(
    context: Context,
    private val onHostFound: (GameHost) -> Unit,
    private val onStatusChanged: (String) -> Unit
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var isScanning = false

    fun startDiscovery() {
        if (isScanning) return
        isScanning = true
        onStatusChanged("Scanning LAN for Apollo / Sunshine PCs…")

        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                isScanning = false
                mainHandler.post { onStatusChanged("Scan failed (code $errorCode)") }
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                isScanning = false
            }

            override fun onDiscoveryStarted(serviceType: String?) = Unit

            override fun onDiscoveryStopped(serviceType: String?) {
                isScanning = false
                mainHandler.post { onStatusChanged("LAN scan stopped") }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType?.contains("_nvstream._tcp") == true) {
                    resolveService(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        }

        discoveryListener = listener
        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            // Stop scanning automatically after 12 seconds to save battery
            mainHandler.postDelayed({ stopDiscovery() }, 12_000L)
        } catch (e: Exception) {
            isScanning = false
            onStatusChanged("LAN discovery unavailable: ${e.localizedMessage ?: "error"}")
        }
    }

    fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        isScanning = false
        try {
            nsdManager.stopServiceDiscovery(listener)
        } catch (_: Exception) {
            // Ignore already stopped
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveService(serviceInfo: NsdServiceInfo) {
        try {
            nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) = Unit

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val hostAddress = resolved.host?.hostAddress ?: return
                    val port = if (resolved.port > 0) resolved.port else DEFAULT_HTTP_PORT
                    val fallbackName = resolved.serviceName ?: hostAddress
                    probeHost(hostAddress, port, fallbackName) { probed ->
                        mainHandler.post { onHostFound(probed) }
                    }
                }
            })
        } catch (_: Exception) {
            // Ignore transient resolve conflict
        }
    }

    /**
     * Queries Apollo / Sunshine's standard /serverinfo endpoint (GameStream protocol).
     */
    fun probeHost(
        address: String,
        httpPort: Int = DEFAULT_HTTP_PORT,
        fallbackName: String = address,
        onResult: (GameHost) -> Unit
    ) {
        executor.execute {
            val cleanAddress = address.trim()
            val urlStr = "http://$cleanAddress:$httpPort/serverinfo"
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 2500
                    readTimeout = 2500
                    requestMethod = "GET"
                }
                val code = connection.responseCode
                if (code in 200..299) {
                    val host = parseServerInfo(
                        stream = connection.inputStream,
                        address = cleanAddress,
                        httpPort = httpPort,
                        fallbackName = fallbackName
                    )
                    mainHandler.post { onResult(host) }
                } else {
                    mainHandler.post {
                        onResult(
                            GameHost(
                                id = cleanAddress,
                                name = fallbackName,
                                address = cleanAddress,
                                httpPort = httpPort,
                                isOnline = false
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                mainHandler.post {
                    onResult(
                        GameHost(
                            id = cleanAddress,
                            name = fallbackName,
                            address = cleanAddress,
                            httpPort = httpPort,
                            isOnline = false
                        )
                    )
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun parseServerInfo(
        stream: InputStream,
        address: String,
        httpPort: Int,
        fallbackName: String
    ): GameHost {
        return try {
            val doc: Document = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(stream)
            val hostname = doc.tagText("hostname").ifBlank { fallbackName }
            val appVersion = doc.tagText("appversion")
            val httpsPort = doc.tagText("HttpsPort").toIntOrNull() ?: DEFAULT_HTTPS_PORT
            val pairStatus = doc.tagText("PairStatus") == "1"
            val uniqueId = doc.tagText("uniqueid").ifBlank { address }
            val serverLabel = when {
                appVersion.startsWith("7.") -> "Apollo / Sunshine"
                else -> "GameStream Host"
            }
            GameHost(
                id = uniqueId,
                name = hostname,
                address = address,
                httpPort = httpPort,
                httpsPort = httpsPort,
                serverType = serverLabel,
                version = appVersion,
                isOnline = true,
                isPaired = pairStatus
            )
        } catch (_: Exception) {
            GameHost(
                id = address,
                name = fallbackName,
                address = address,
                httpPort = httpPort,
                isOnline = true
            )
        }
    }

    private fun Document.tagText(name: String): String {
        val nodes = getElementsByTagName(name)
        return if (nodes.length > 0) nodes.item(0)?.textContent?.trim().orEmpty() else ""
    }

    fun release() {
        stopDiscovery()
        executor.shutdownNow()
    }

    companion object {
        const val SERVICE_TYPE = "_nvstream._tcp."
        const val DEFAULT_HTTP_PORT = 47989
        const val DEFAULT_HTTPS_PORT = 47984
    }
}
