package com.syp.hotspottiles

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

class PairingReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessAdbManager.ACTION_PAIRING_REPLY) return
        val rawInput = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(WirelessAdbManager.KEY_PAIRING_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()

        val (code, port) = parseCodeAndPort(rawInput)
        if (code.length != 6) {
            WirelessAdbManager.postPairingNotification(
                context,
                statusText = "Invalid code '$rawInput'. Reply with 6 digits (or code:port).",
                includeInput = true,
            )
            return
        }

        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        WirelessAdbManager.postPairingNotification(
            appCtx,
            statusText = if (port != null) "Pairing on port $port..." else "Discovering pairing port and pairing...",
            includeInput = false,
        )

        HotspotClient.executor.execute {
            try {
                val pairResult = WirelessAdbManager.pair(appCtx, code, port)
                if (!pairResult.ok) {
                    WirelessAdbManager.postPairingNotification(
                        appCtx,
                        statusText = pairResult.message,
                        includeInput = true,
                    )
                } else {
                    val startResult = WirelessAdbManager.startDaemon(appCtx)
                    if (startResult.ok) {
                        WirelessAdbManager.postPairingNotification(
                            appCtx,
                            statusText = "Paired and service started (uid=2000). You're all set!",
                            includeInput = false,
                        )
                    } else {
                        WirelessAdbManager.postPairingNotification(
                            appCtx,
                            statusText = "Paired! Open HotspotTiles and tap Start Service (${startResult.message}).",
                            includeInput = false,
                        )
                    }
                }
                appCtx.sendBroadcast(
                    Intent(WirelessAdbManager.ACTION_STATUS_CHANGED).setPackage(appCtx.packageName),
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun parseCodeAndPort(raw: String): Pair<String, Int?> {
        val parts = raw.split(':', ' ', ',').map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> {
                val p0Digits = parts[0].filter { it.isDigit() }
                val p1Digits = parts[1].filter { it.isDigit() }
                if (p0Digits.length == 6) {
                    p0Digits to p1Digits.toIntOrNull()
                } else if (p1Digits.length == 6) {
                    p1Digits to p0Digits.toIntOrNull()
                } else {
                    raw.filter { it.isDigit() } to null
                }
            }
            else -> raw.filter { it.isDigit() } to null
        }
    }
}
