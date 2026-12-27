package com.syp.hotspottiles

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class HotspotUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != HotspotTileController.ACTION_HOTSPOT_STATE_CHANGED) return
        val wifiState = intent.getIntExtra(HotspotTileController.EXTRA_WIFI_AP_STATE, -1)
        val reason = intent.getStringExtra("reason").orEmpty()
        val statusJson = intent.getStringExtra("status_json")
        Log.i(
            HotspotTileController.TAG,
            "HotspotUpdateReceiver received ACTION_HOTSPOT_STATE_CHANGED wifi_state=$wifiState reason=$reason hasJson=${!statusJson.isNullOrEmpty()}",
        )
        HotspotTileController.onDaemonStateBroadcast(context.applicationContext, statusJson)
    }
}
