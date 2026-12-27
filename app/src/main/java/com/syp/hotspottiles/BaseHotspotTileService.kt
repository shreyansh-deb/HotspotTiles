package com.syp.hotspottiles

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log

abstract class BaseHotspotTileService(
    val presetId: Int,
    private val labelRes: Int,
    private val activeSubtitleRes: Int,
) : TileService() {

    fun tileLabel(): String = getString(labelRes)

    fun activeSubtitle(status: HotspotStatus): String {
        return if (presetId == HotspotStatus.PRESET_5GHZ_WIFI6 && status.capabilities?.supportsWifi6 == false) {
            "5 GHz"
        } else {
            getString(activeSubtitleRes)
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        HotspotTileController.onTileStartListening(this)
    }

    override fun onStopListening() {
        HotspotTileController.onTileStopListening(this)
        super.onStopListening()
    }

    override fun onDestroy() {
        HotspotTileController.onTileStopListening(this)
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        HotspotTileController.onTileClicked(this)
    }

    fun setSwitchingSubtitle() {
        val tile = qsTile
        if (tile == null) {
            Log.w(HotspotTileController.TAG, "${javaClass.simpleName}.setSwitchingSubtitle skipped: qsTile is null")
            return
        }
        tile.label = getString(labelRes)
        tile.subtitle = "Switching..."
        tile.updateTile()
        Log.i(HotspotTileController.TAG, "${javaClass.simpleName}.setSwitchingSubtitle -> updateTile()")
    }

    fun applyTileState(labelText: String, state: Int, subtitleText: String) {
        val tile = qsTile
        if (tile == null) {
            Log.w(
                HotspotTileController.TAG,
                "${javaClass.simpleName}.applyTileState skipped: qsTile is null (state=$state, sub=$subtitleText)",
            )
            return
        }
        tile.label = labelText
        tile.state = state
        tile.subtitle = subtitleText
        tile.updateTile()
        Log.i(
            HotspotTileController.TAG,
            "${javaClass.simpleName}.updateTile state=$state sub=$subtitleText",
        )
    }

    @Suppress("DEPRECATION")
    fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                presetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
