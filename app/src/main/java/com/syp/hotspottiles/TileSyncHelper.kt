package com.syp.hotspottiles

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.service.quicksettings.TileService

object TileSyncHelper {

    val ALL_TILE_CLASSES: Array<Class<out TileService>> = arrayOf(
        Hotspot24TileService::class.java,
        Hotspot5TileService::class.java,
        HotspotDualTileService::class.java,
    )

    fun isTileEnabled(context: Context, tileClass: Class<out TileService>): Boolean {
        val component = ComponentName(context, tileClass)
        val setting = context.packageManager.getComponentEnabledSetting(component)
        val enabledByDefault = tileClass != HotspotDualTileService::class.java
        return when (setting) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> enabledByDefault
        }
    }

    fun requestAllTilesUpdate(context: Context) {
        val appCtx = context.applicationContext
        for (tileClass in ALL_TILE_CLASSES) {
            if (isTileEnabled(appCtx, tileClass)) {
                runCatching {
                    TileService.requestListeningState(appCtx, ComponentName(appCtx, tileClass))
                }
            }
        }
    }
}
