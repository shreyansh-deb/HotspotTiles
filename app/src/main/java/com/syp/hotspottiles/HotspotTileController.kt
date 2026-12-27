package com.syp.hotspottiles

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object HotspotTileController {

    const val TAG = "HotspotTiles"
    const val ACTION_WIFI_AP_STATE_CHANGED = "android.net.wifi.WIFI_AP_STATE_CHANGED"
    const val ACTION_HOTSPOT_STATE_CHANGED = "com.syp.hotspottiles.ACTION_HOTSPOT_STATE_CHANGED"
    const val EXTRA_WIFI_AP_STATE = "wifi_state"
    const val WIFI_AP_STATE_DISABLED = 11
    const val WIFI_AP_STATE_ENABLED = 13
    private const val WAKE_COOLDOWN_MS = 400L

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val isBusy = AtomicBoolean(false)
    private val activeTiles = CopyOnWriteArraySet<BaseHotspotTileService>()
    private val lastWakeMsByClass = ConcurrentHashMap<Class<out TileService>, Long>()
    private val pendingWakeRunnables = ConcurrentHashMap<Class<out TileService>, Runnable>()
    private val receiverLock = Any()

    @Volatile
    private var receiverRegistered = false

    @Volatile
    private var registeredAppContext: Context? = null

    @Volatile
    private var pendingDaemonStatus: HotspotStatus? = null

    @Volatile
    private var pendingDaemonStatusAtMs: Long = 0L

    private val apStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_WIFI_AP_STATE_CHANGED) return
            val wifiState = intent.getIntExtra(EXTRA_WIFI_AP_STATE, -1)
            Log.i(TAG, "Dynamic WIFI_AP_STATE_CHANGED wifi_state=$wifiState isBusy=${isBusy.get()}")
            if ((wifiState == WIFI_AP_STATE_DISABLED || wifiState == WIFI_AP_STATE_ENABLED) &&
                !isBusy.get()
            ) {
                syncAllTiles(context.applicationContext, wakeOthers = true, excludeClass = null)
            }
        }
    }

    fun onDaemonStateBroadcast(context: Context, statusJson: String?) {
        if (!statusJson.isNullOrEmpty()) {
            val parsed = HotspotStatus.parse(statusJson, daemonOnline = true)
            pendingDaemonStatus = parsed
            pendingDaemonStatusAtMs = SystemClock.elapsedRealtime()
            applyStatusToAllTiles(context.applicationContext, parsed, wakeOthers = true, excludeClass = null)
        } else {
            wakeAllEnabledTiles(context.applicationContext)
        }
    }

    fun onTileStartListening(tile: BaseHotspotTileService) {
        Log.i(TAG, "${tile.javaClass.simpleName}.onStartListening qsTile=${tile.qsTile != null}")
        activeTiles.add(tile)
        ensureReceiverRegistered(tile.applicationContext)
        // Always unconditionally fetch fresh status and update this tile's qsTile (never skip due to isBusy)
        executor.execute {
            val status = HotspotClient.getStatus()
            Log.i(
                TAG,
                "${tile.javaClass.simpleName} startListening status: ok=${status.ok} online=${status.daemonOnline} enabled=${status.enabled} preset=${status.activePreset} err=${status.error?.lineSequence()?.firstOrNull()}",
            )
            // If socket was momentarily blocked in background, use a fresh daemon broadcast status (<3s) as fallback
            val effective = if (!status.daemonOnline && pendingDaemonStatus != null &&
                (SystemClock.elapsedRealtime() - pendingDaemonStatusAtMs) < 3000L
            ) {
                pendingDaemonStatus!!
            } else {
                status
            }
            mainHandler.post {
                applyStatusToSingleTile(tile, effective)
                for (other in activeTiles) {
                    if (other !== tile) {
                        applyStatusToSingleTile(other, effective)
                    }
                }
            }
        }
    }

    fun onTileStopListening(tile: BaseHotspotTileService) {
        Log.i(TAG, "${tile.javaClass.simpleName}.onStopListening")
        activeTiles.remove(tile)
        maybeUnregisterReceiver()
    }

    fun syncAllTiles(
        context: Context,
        wakeOthers: Boolean = true,
        excludeClass: Class<out TileService>? = null,
    ) {
        val appCtx = context.applicationContext
        executor.execute {
            val status = HotspotClient.getStatus()
            applyStatusToAllTiles(appCtx, status, wakeOthers = wakeOthers, excludeClass = excludeClass)
        }
    }

    fun wakeAllEnabledTiles(context: Context, excludeClass: Class<out TileService>? = null) {
        val appCtx = context.applicationContext
        val targets = TileSyncHelper.ALL_TILE_CLASSES.filter { it != excludeClass }
        requestWakeForTiles(appCtx, targets)
    }

    fun onTileClicked(tile: BaseHotspotTileService) {
        val tileName = tile.javaClass.simpleName
        if (!isBusy.compareAndSet(false, true)) {
            Log.i(TAG, "$tileName.onClick ignored (busy)")
            return
        }
        Log.i(TAG, "$tileName.onClick preset=${tile.presetId} qsTile=${tile.qsTile != null}")
        val appCtx = tile.applicationContext
        executor.execute {
            try {
                if (!HotspotClient.isDaemonReachable()) {
                    Log.w(TAG, "$tileName.onClick daemon offline -> opening MainActivity")
                    val offline = HotspotClient.getStatus()
                    applyStatusToAllTiles(appCtx, offline, wakeOthers = true, excludeClass = tile.javaClass)
                    mainHandler.post { tile.openMainActivity() }
                    return@execute
                }

                // Keep qsTile.state unchanged until togglePreset() + getStatus() finish
                mainHandler.post { tile.setSwitchingSubtitle() }

                val toggleResult = HotspotClient.togglePreset(tile.presetId)
                Log.i(
                    TAG,
                    "$tileName togglePreset(${tile.presetId}) -> ok=${toggleResult.ok} enabled=${toggleResult.enabled} preset=${toggleResult.activePreset} err=${toggleResult.error?.lineSequence()?.firstOrNull()}",
                )
                Thread.sleep(200L)
                val settled = HotspotClient.getStatus()
                Log.i(
                    TAG,
                    "$tileName settled status -> ok=${settled.ok} online=${settled.daemonOnline} enabled=${settled.enabled} preset=${settled.activePreset}",
                )
                mainHandler.post {
                    // Always update the tapped tile directly AND any live tiles,
                    // then always wake sibling enabled tile(s) via requestListeningState (400ms cooldown)
                    applyStatusToSingleTile(tile, settled)
                    for (live in activeTiles) {
                        if (live !== tile) {
                            applyStatusToSingleTile(live, settled)
                        }
                    }
                    // If the tapped tile itself already stopped listening (qsTile == null), wake it too
                    val exclude = if (tile.qsTile != null && activeTiles.contains(tile)) tile.javaClass else null
                    wakeAllEnabledTiles(appCtx, excludeClass = exclude)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "$tileName.onClick failed", t)
                val fallback = HotspotClient.getStatus()
                applyStatusToAllTiles(appCtx, fallback, wakeOthers = true, excludeClass = null)
            } finally {
                isBusy.set(false)
            }
        }
    }

    fun applyStatusToAllTiles(
        context: Context,
        status: HotspotStatus,
        wakeOthers: Boolean = true,
        excludeClass: Class<out TileService>? = null,
    ) {
        val appCtx = context.applicationContext
        val dispatch = Runnable {
            for (tile in activeTiles) {
                applyStatusToSingleTile(tile, status)
            }
            if (wakeOthers) {
                wakeAllEnabledTiles(appCtx, excludeClass = excludeClass)
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch.run()
        } else {
            mainHandler.post(dispatch)
        }
    }

    private fun applyStatusToSingleTile(tile: BaseHotspotTileService, status: HotspotStatus) {
        val daemonOffline = !status.daemonOnline || !status.ok
        if (daemonOffline) {
            tile.applyTileState(
                labelText = tile.tileLabel(),
                state = Tile.STATE_INACTIVE,
                subtitleText = "Offline",
            )
        } else {
            val isActive = status.enabled && (status.activePreset == tile.presetId)
            tile.applyTileState(
                labelText = tile.tileLabel(),
                state = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
                subtitleText = if (isActive) tile.activeSubtitle(status) else "Off",
            )
        }
    }

    private fun requestWakeForTiles(appCtx: Context, classes: Iterable<Class<out TileService>>) {
        val now = SystemClock.elapsedRealtime()
        for (tileClass in classes) {
            if (!TileSyncHelper.isTileEnabled(appCtx, tileClass)) continue
            val prev = lastWakeMsByClass[tileClass] ?: 0L
            val elapsed = now - prev
            if (elapsed >= WAKE_COOLDOWN_MS) {
                pendingWakeRunnables.remove(tileClass)?.let { mainHandler.removeCallbacks(it) }
                lastWakeMsByClass[tileClass] = now
                invokeRequestListening(appCtx, tileClass)
            } else {
                // Trailing-edge coalesce: never drop a state update arriving inside the cooldown window
                val delayMs = (WAKE_COOLDOWN_MS - elapsed).coerceAtLeast(50L)
                pendingWakeRunnables.remove(tileClass)?.let { mainHandler.removeCallbacks(it) }
                val deferred = Runnable {
                    pendingWakeRunnables.remove(tileClass)
                    lastWakeMsByClass[tileClass] = SystemClock.elapsedRealtime()
                    invokeRequestListening(appCtx, tileClass)
                }
                pendingWakeRunnables[tileClass] = deferred
                mainHandler.postDelayed(deferred, delayMs)
                Log.i(TAG, "requestListeningState coalesced (+${delayMs}ms) -> ${tileClass.simpleName}")
            }
        }
    }

    private fun invokeRequestListening(appCtx: Context, tileClass: Class<out TileService>) {
        Log.i(TAG, "requestListeningState -> ${tileClass.simpleName}")
        runCatching {
            TileService.requestListeningState(appCtx, ComponentName(appCtx, tileClass))
        }.onFailure { err ->
            Log.w(TAG, "requestListeningState failed for ${tileClass.simpleName}: ${err.message}")
        }
    }

    private fun ensureReceiverRegistered(appCtx: Context) {
        synchronized(receiverLock) {
            if (receiverRegistered) return
            val filter = IntentFilter(ACTION_WIFI_AP_STATE_CHANGED)
            runCatching {
                ContextCompat.registerReceiver(
                    appCtx,
                    apStateReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED,
                )
                registeredAppContext = appCtx
                receiverRegistered = true
                Log.i(TAG, "Registered dynamic WIFI_AP_STATE_CHANGED receiver")
            }.onFailure { err ->
                Log.w(TAG, "Failed to register dynamic receiver: ${err.message}")
            }
        }
    }

    private fun maybeUnregisterReceiver() {
        synchronized(receiverLock) {
            if (!receiverRegistered || activeTiles.isNotEmpty()) return
            registeredAppContext?.let { ctx ->
                runCatching { ctx.unregisterReceiver(apStateReceiver) }
            }
            registeredAppContext = null
            receiverRegistered = false
            Log.i(TAG, "Unregistered dynamic WIFI_AP_STATE_CHANGED receiver")
        }
    }
}
