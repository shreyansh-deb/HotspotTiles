package com.syp.hotspottiles

import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class WifiCapabilities(
    val supports24Ghz: Boolean = true,
    val supports5Ghz: Boolean = true,
    val supports6Ghz: Boolean = false,
    val supportsBridgedAp: Boolean = false,
    val supportsWifi6: Boolean = false,
    val softApChannels24gCount: Int = -1,
    val softApChannels5gCount: Int = -1,
    val softApChannels6gCount: Int = -1,
    val source: String = "unknown",
) {
    companion object {
        fun fromJson(obj: JSONObject?): WifiCapabilities? {
            if (obj == null) return null
            return WifiCapabilities(
                supports24Ghz = obj.optBoolean("supports24Ghz", true),
                supports5Ghz = obj.optBoolean("supports5Ghz", false),
                supports6Ghz = obj.optBoolean("supports6Ghz", false),
                supportsBridgedAp = obj.optBoolean("supportsBridgedAp", false),
                supportsWifi6 = obj.optBoolean("supportsWifi6", false),
                softApChannels24gCount = obj.optInt("softApChannels24gCount", -1),
                softApChannels5gCount = obj.optInt("softApChannels5gCount", -1),
                softApChannels6gCount = obj.optInt("softApChannels6gCount", -1),
                source = obj.optString("source", "unknown"),
            )
        }
    }
}

data class HotspotStatus(
    val ok: Boolean,
    val enabled: Boolean,
    val activePreset: Int,
    val band: Int,
    val bandLabel: String,
    val channelCount: Int,
    val wifi6: Boolean,
    val ssid: String,
    val capabilities: WifiCapabilities?,
    val error: String?,
    val daemonOnline: Boolean,
    val raw: String,
) {
    fun matchesPreset(preset: Int): Boolean {
        if (!enabled) return false
        if (activePreset in PRESET_24GHZ..PRESET_DUAL_BAND) {
            return activePreset == preset
        }
        return when (preset) {
            PRESET_24GHZ -> band == 1 && channelCount < 2 && !wifi6
            PRESET_5GHZ_WIFI6 -> (band == 2 || band == 3) && channelCount < 2
            PRESET_DUAL_BAND -> channelCount >= 2
            else -> false
        }
    }

    companion object {
        const val PRESET_24GHZ = 1
        const val PRESET_5GHZ_WIFI6 = 2
        const val PRESET_DUAL_BAND = 3

        fun parse(rawJson: String, daemonOnline: Boolean = true): HotspotStatus {
            return try {
                val obj = JSONObject(rawJson)
                val err = if (obj.isNull("error")) null else obj.optString("error").takeIf { it.isNotEmpty() }
                val band = obj.optInt("band", -1)
                val caps = WifiCapabilities.fromJson(obj.optJSONObject("capabilities"))
                HotspotStatus(
                    ok = obj.optBoolean("ok", err == null),
                    enabled = obj.optBoolean("enabled", false),
                    activePreset = obj.optInt("activePreset", 0),
                    band = band,
                    bandLabel = obj.optString("bandLabel", "Band $band"),
                    channelCount = obj.optInt("channelCount", 1),
                    wifi6 = obj.optBoolean("wifi6", false),
                    ssid = obj.optString("ssid", ""),
                    capabilities = caps,
                    error = err,
                    daemonOnline = daemonOnline,
                    raw = rawJson,
                )
            } catch (t: Throwable) {
                HotspotStatus(
                    ok = false,
                    enabled = false,
                    activePreset = 0,
                    band = -1,
                    bandLabel = "Unknown",
                    channelCount = 0,
                    wifi6 = false,
                    ssid = "",
                    capabilities = null,
                    error = "JSON parse error: ${t.message}",
                    daemonOnline = daemonOnline,
                    raw = rawJson,
                )
            }
        }
    }
}

object HotspotClient {

    const val DAEMON_HOST = "127.0.0.1"
    const val DAEMON_PORT = 24567
    private const val CONNECT_TIMEOUT_MS = 2000
    private const val PING_READ_TIMEOUT_MS = 2000
    private const val STATUS_READ_TIMEOUT_MS = 5000
    private const val ACTION_READ_TIMEOUT_MS = 20_000

    val executor: ExecutorService = Executors.newSingleThreadExecutor()

    fun isDaemonReachable(): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "isDaemonReachable must not be called on the main thread"
        }
        return try {
            val response = sendCommand("PING", PING_READ_TIMEOUT_MS)
            response != null && runCatching {
                JSONObject(response).optBoolean("daemon", false)
            }.getOrDefault(false)
        } catch (_: IOException) {
            false
        }
    }

    fun getStatus(): HotspotStatus = callDaemon("STATUS", STATUS_READ_TIMEOUT_MS)

    fun getCapabilities(): WifiCapabilities? {
        val status = callDaemon("CAPABILITIES", STATUS_READ_TIMEOUT_MS)
        return status.capabilities
    }

    fun togglePreset(preset: Int): HotspotStatus = callDaemon("PRESET $preset", ACTION_READ_TIMEOUT_MS)

    fun stopHotspot(): HotspotStatus = callDaemon("STOP", ACTION_READ_TIMEOUT_MS)

    private fun callDaemon(command: String, readTimeoutMs: Int): HotspotStatus {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "HotspotClient must not be called on the main thread"
        }
        return try {
            val response = sendCommand(command, readTimeoutMs)
            if (response != null) {
                HotspotStatus.parse(response, daemonOnline = true)
            } else {
                offlineStatus("Daemon returned empty response for $command")
            }
        } catch (e: IOException) {
            offlineStatus("Service stopped (${e.message ?: "connection failed"})")
        }
    }

    private fun sendCommand(command: String, readTimeoutMs: Int): String? {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(DAEMON_HOST, DAEMON_PORT), CONNECT_TIMEOUT_MS)
            socket.soTimeout = readTimeoutMs
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            writer.write(command)
            writer.write("\n")
            writer.flush()
            return reader.readLine()?.takeIf { it.isNotEmpty() }
        }
    }

    private fun offlineStatus(message: String): HotspotStatus {
        val raw = JSONObject().apply {
            put("ok", false)
            put("enabled", false)
            put("activePreset", 0)
            put("band", -1)
            put("wifi6", false)
            put("ssid", "")
            put("error", message)
        }.toString(2)
        return HotspotStatus.parse(raw, daemonOnline = false)
    }
}
