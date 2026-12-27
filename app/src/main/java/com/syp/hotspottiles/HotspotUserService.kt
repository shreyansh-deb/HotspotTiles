package com.syp.hotspottiles

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.SparseIntArray
import org.json.JSONArray
import org.json.JSONObject
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class HotspotUserService : IHotspotService.Stub() {

    private val lock = Any()
    private val contextLock = Any()
    private val initNotes = StringBuilder()

    @Volatile
    private var cachedShellContext: Context? = null

    @Volatile
    private var cachedWifiManager: WifiManager? = null

    @Volatile
    private var cachedIWifiManager: Any? = null

    @Volatile
    private var cachedTetheringManager: Any? = null

    @Volatile
    private var cachedCapabilities: HardwareCapabilities? = null

    @Volatile
    private var persistentSoftApCallback: Any? = null

    @Volatile
    private var lastBroadcastKey: String? = null

    @Volatile
    private var stateWatchStarted = false

    private val notifyExecutor = Executors.newSingleThreadExecutor()

    fun startStateMonitor() {
        try {
            val ctx = obtainShellContext()
            val wm = getWifiManager(ctx)
            val tm = getTetheringManager(ctx)
            val caps = getOrProbeCapabilities(wm)

            grantBackgroundAccess(ctx)

            if (persistentSoftApCallback == null) {
                val cbInterface = Class.forName("android.net.wifi.WifiManager\$SoftApCallback")
                val proxy = Proxy.newProxyInstance(
                    cbInterface.classLoader,
                    arrayOf(cbInterface),
                ) { proxyObj, method, args ->
                    when (method.name) {
                        "equals" -> return@newProxyInstance proxyObj === args?.firstOrNull()
                        "hashCode" -> return@newProxyInstance System.identityHashCode(proxyObj)
                        "toString" -> return@newProxyInstance "HotspotDaemonStateMonitor"
                        "onStateChanged" -> {
                            val raw = args?.getOrNull(0) ?: return@newProxyInstance null
                            val state = when (raw) {
                                is Int -> raw
                                else -> runCatching {
                                    raw.javaClass.getMethod("getState").invoke(raw) as Int
                                }.getOrDefault(-1)
                            }
                            if (state == WIFI_AP_STATE_DISABLED ||
                                state == WIFI_AP_STATE_ENABLED ||
                                state == WIFI_AP_STATE_FAILED
                            ) {
                                notifyExecutor.execute {
                                    runCatching { Thread.sleep(150L) }
                                    maybeNotifyStateChanged(ctx, wm, tm, caps, "softApCallback")
                                }
                            }
                        }
                    }
                    null
                }
                val register = wm.javaClass.getMethod("registerSoftApCallback", Executor::class.java, cbInterface)
                register.invoke(wm, notifyExecutor, proxy)
                persistentSoftApCallback = proxy
                println("HotspotDaemon SoftApCallback state monitor registered")
                System.out.flush()
            }

            if (!stateWatchStarted) {
                stateWatchStarted = true
                Thread({
                    while (true) {
                        runCatching {
                            Thread.sleep(600L)
                            val snap = readApState(wm, tm, caps)
                            if (snap.wifiApState == WIFI_AP_STATE_DISABLED ||
                                snap.wifiApState == WIFI_AP_STATE_ENABLED ||
                                snap.wifiApState == WIFI_AP_STATE_FAILED
                            ) {
                                val key = "${snap.wifiApState}:${snap.activePreset}"
                                if (key != lastBroadcastKey) {
                                    notifyExecutor.execute {
                                        maybeNotifyStateChanged(ctx, wm, tm, caps, "stateWatch")
                                    }
                                }
                            }
                        }
                    }
                }, "HotspotDaemon-StateWatch").apply {
                    isDaemon = true
                    start()
                }
                println("HotspotDaemon state watcher started")
                System.out.flush()
            }

            notifyExecutor.execute {
                maybeNotifyStateChanged(ctx, wm, tm, caps, "daemon_started", force = true)
            }
        } catch (t: Throwable) {
            System.err.println("HotspotDaemon startStateMonitor error: ${unwrap(t).message}")
            System.err.flush()
        }
    }

    private fun grantBackgroundAccess(ctx: Context) {
        runCatching {
            val out1 = ProcessBuilder("/system/bin/cmd", "deviceidle", "whitelist", "+$APP_PACKAGE")
                .redirectErrorStream(true).start().let { p ->
                    val s = p.inputStream.bufferedReader().readText().trim()
                    p.waitFor(3000L, TimeUnit.MILLISECONDS)
                    s
                }
            val uid = ctx.packageManager.getPackageUid(APP_PACKAGE, 0)
            val out2 = ProcessBuilder("/system/bin/cmd", "netpolicy", "add", "restrict-background-whitelist", uid.toString())
                .redirectErrorStream(true).start().let { p ->
                    val s = p.inputStream.bufferedReader().readText().trim()
                    p.waitFor(3000L, TimeUnit.MILLISECONDS)
                    s
                }
            println("HotspotDaemon bg whitelist uid=$uid deviceidle=[$out1] netpolicy=[$out2]")
            System.out.flush()
        }.onFailure { err ->
            System.err.println("HotspotDaemon grantBackgroundAccess warning: ${err.message}")
            System.err.flush()
        }
    }

    private fun maybeNotifyStateChanged(
        ctx: Context,
        wm: WifiManager,
        tm: Any,
        caps: HardwareCapabilities,
        reason: String,
        force: Boolean = false,
    ) {
        val snap = readApState(wm, tm, caps)
        val key = "${snap.wifiApState}:${snap.activePreset}"
        if (!force && key == lastBroadcastKey) return
        lastBroadcastKey = key
        val statusJson = buildStatusJson(wm, tm, caps, action = "broadcast_$reason", note = "").toString()
        sendExplicitStateBroadcast(ctx, snap.wifiApState, reason, statusJson)
    }

    private fun sendExplicitStateBroadcast(ctx: Context, wifiState: Int, reason: String, statusJson: String) {
        try {
            val intent = Intent(ACTION_HOTSPOT_STATE_CHANGED).apply {
                setPackage(APP_PACKAGE)
                component = ComponentName(APP_PACKAGE, APP_UPDATE_RECEIVER)
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                putExtra("wifi_state", wifiState)
                putExtra("reason", reason)
                putExtra("status_json", statusJson)
            }
            ctx.sendBroadcast(intent)
            println("HotspotDaemon sent explicit broadcast wifi_state=$wifiState reason=$reason")
            System.out.flush()
        } catch (t: Throwable) {
            System.err.println("ctx.sendBroadcast failed (${unwrap(t).message}), falling back to cmd activity broadcast")
            System.err.flush()
            runCatching {
                ProcessBuilder(
                    "/system/bin/cmd",
                    "activity",
                    "broadcast",
                    "--user",
                    "0",
                    "-f",
                    "32",
                    "-a",
                    ACTION_HOTSPOT_STATE_CHANGED,
                    "-n",
                    "$APP_PACKAGE/$APP_UPDATE_RECEIVER",
                    "--ei",
                    "wifi_state",
                    wifiState.toString(),
                    "--es",
                    "reason",
                    reason,
                    "--es",
                    "status_json",
                    statusJson,
                ).redirectErrorStream(true).start().waitFor(3000L, TimeUnit.MILLISECONDS)
            }
        }
    }

    init {
        try {
            HiddenApiBypass.addHiddenApiExemptions("")
            initNotes.append("HiddenApiBypass=ok; ")
        } catch (t: Throwable) {
            initNotes.append("HiddenApiBypassError=").append(unwrap(t).stackTraceToString()).append("; ")
        }
        if (Looper.myLooper() != null && Looper.myLooper() == Looper.getMainLooper()) {
            try {
                cachedShellContext = createShellContextOnCurrentThread()
                initNotes.append("shellContext=ok; ")
            } catch (t: Throwable) {
                initNotes.append("shellContextInitError=").append(unwrap(t).message).append("; ")
            }
        }
    }

    override fun getStatus(): String {
        return try {
            val ctx = obtainShellContext()
            val wm = getWifiManager(ctx)
            val tm = getTetheringManager(ctx)
            val caps = getOrProbeCapabilities(wm)
            buildStatusJson(wm, tm, caps, action = "status", note = initNotes.toString().trim()).toString(2)
        } catch (t: Throwable) {
            errorJson("getStatus", t).toString(2)
        }
    }

    override fun getCapabilities(): String {
        return try {
            val ctx = obtainShellContext()
            val wm = getWifiManager(ctx)
            val caps = probeCapabilities(wm)
            if (caps.source != "fallback") {
                cachedCapabilities = caps
            }
            JSONObject().apply {
                put("ok", true)
                put("action", "capabilities")
                put("capabilities", caps.toJson())
                put("error", JSONObject.NULL)
            }.toString(2)
        } catch (t: Throwable) {
            errorJson("getCapabilities", t).toString(2)
        }
    }

    override fun togglePreset(preset: Int): String {
        synchronized(lock) {
            if (preset !in PRESET_24GHZ..PRESET_DUAL_BAND) {
                return JSONObject().apply {
                    put("ok", false)
                    put("preset", preset)
                    put("error", "Invalid preset: $preset (expected 1, 2, or 3)")
                }.toString(2)
            }

            return try {
                val ctx = obtainShellContext()
                val wm = getWifiManager(ctx)
                val tm = getTetheringManager(ctx)
                val caps = getOrProbeCapabilities(wm)

                if (preset == PRESET_5GHZ_WIFI6 && !caps.supports5Ghz) {
                    val json = buildStatusJson(wm, tm, caps, action = "unsupported_preset_2", note = initNotes.toString().trim())
                    json.put("ok", false)
                    json.put("preset", preset)
                    json.put("error", "5 GHz hotspot is not supported on this device")
                    return json.toString(2)
                }

                if (preset == PRESET_DUAL_BAND && !caps.supportsBridgedAp) {
                    val json = buildStatusJson(wm, tm, caps, action = "unsupported_preset_3", note = initNotes.toString().trim())
                    json.put("ok", false)
                    json.put("preset", preset)
                    json.put("error", "Simultaneous dual-band AP is not supported on this device")
                    return json.toString(2)
                }

                val currentState = readApState(wm, tm, caps)

                // Case A: Same preset already ON -> stop cleanly
                if (currentState.enabled && currentState.activePreset == preset) {
                    val stopState = stopWifiTethering(wm, tm, timeoutMs = 4000L)
                    Thread.sleep(150L)
                    val json = buildStatusJson(wm, tm, caps, action = "stopped_matching_preset_$preset", note = "${initNotes}stopState=$stopState")
                    json.put("ok", stopState == WIFI_AP_STATE_DISABLED)
                    json.put("preset", preset)
                    if (stopState != WIFI_AP_STATE_DISABLED) {
                        json.put("error", "stopTethering settled at state=$stopState")
                    }
                    return json.toString(2)
                }

                val applied: AppliedPreset
                val tetherResult: String
                val finalState: Int
                val isActiveOrTransitioning = currentState.enabled ||
                    currentState.wifiApState == WIFI_AP_STATE_ENABLING ||
                    currentState.wifiApState == WIFI_AP_STATE_DISABLING

                if (isActiveOrTransitioning) {
                    // Case B: Different preset already ON (or transitioning) -> stop, pause, reconfigure, start
                    val stopState = if (currentState.wifiApState == WIFI_AP_STATE_DISABLING) {
                        waitForApState(wm, targetState = WIFI_AP_STATE_DISABLED, timeoutMs = 4000L)
                    } else {
                        stopWifiTethering(wm, tm, timeoutMs = 4000L)
                    }
                    Thread.sleep(200L)
                    if (stopState == WIFI_AP_STATE_FAILED) {
                        val json = buildStatusJson(wm, tm, caps, action = "stop_failed_preset_$preset", note = "${initNotes}stopState=$stopState")
                        json.put("ok", false)
                        json.put("preset", preset)
                        json.put("error", "Hotspot failed while stopping before preset $preset (state=$stopState)")
                        return json.toString(2)
                    }
                    applied = applySoftApPreset(wm, currentState.rawConfig, preset, caps)
                    tetherResult = startWifiTethering(tm)
                    finalState = if (tetherResult.startsWith("failed(")) {
                        readWifiApState(wm)
                    } else {
                        waitForApState(wm, targetState = WIFI_AP_STATE_ENABLED, timeoutMs = 5000L)
                    }
                    Thread.sleep(150L)
                } else {
                    // Case C: Currently OFF -> configure, start, settle
                    applied = applySoftApPreset(wm, currentState.rawConfig, preset, caps)
                    tetherResult = startWifiTethering(tm)
                    finalState = if (tetherResult.startsWith("failed(")) {
                        readWifiApState(wm)
                    } else {
                        waitForApState(wm, targetState = WIFI_AP_STATE_ENABLED, timeoutMs = 5000L)
                    }
                    Thread.sleep(150L)
                }

                val startedOk = tetherResult.startsWith("started") && finalState == WIFI_AP_STATE_ENABLED
                val json = buildStatusJson(
                    wm = wm,
                    tm = tm,
                    caps = caps,
                    action = if (currentState.enabled) "restarted_preset_$preset" else "started_preset_$preset",
                    note = "${initNotes}applied=${applied.label}, wifi6=${applied.wifi6}, tetherResult=$tetherResult, finalState=$finalState",
                )
                json.put("ok", startedOk)
                json.put("preset", preset)
                if (!startedOk) {
                    json.put("error", "startTethering result=$tetherResult, finalState=$finalState")
                }
                json.toString(2)
            } catch (t: Throwable) {
                errorJson("togglePreset($preset)", t).toString(2)
            }
        }
    }

    override fun stopHotspot(): String {
        synchronized(lock) {
            return try {
                val ctx = obtainShellContext()
                val wm = getWifiManager(ctx)
                val tm = getTetheringManager(ctx)
                val caps = getOrProbeCapabilities(wm)
                val stopState = stopWifiTethering(wm, tm, timeoutMs = 4000L)
                Thread.sleep(150L)
                val json = buildStatusJson(wm, tm, caps, action = "stopped", note = "${initNotes}stopState=$stopState")
                json.put("ok", stopState == WIFI_AP_STATE_DISABLED)
                if (stopState != WIFI_AP_STATE_DISABLED) {
                    json.put("error", "stopTethering settled at state=$stopState")
                }
                json.toString(2)
            } catch (t: Throwable) {
                errorJson("stopHotspot", t).toString(2)
            }
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private data class HardwareCapabilities(
        val supports24Ghz: Boolean,
        val supports5Ghz: Boolean,
        val supports6Ghz: Boolean,
        val supportsBridgedAp: Boolean,
        val supportsWifi6: Boolean,
        val channels24gCount: Int,
        val channels5gCount: Int,
        val channels6gCount: Int,
        val source: String,
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("supports24Ghz", supports24Ghz)
            put("supports5Ghz", supports5Ghz)
            put("supports6Ghz", supports6Ghz)
            put("supportsBridgedAp", supportsBridgedAp)
            put("supportsWifi6", supportsWifi6)
            put("softApChannels24gCount", channels24gCount)
            put("softApChannels5gCount", channels5gCount)
            put("softApChannels6gCount", channels6gCount)
            put("source", source)
        }
    }

    private fun getOrProbeCapabilities(wm: WifiManager): HardwareCapabilities {
        cachedCapabilities?.let { return it }
        synchronized(contextLock) {
            cachedCapabilities?.let { return it }
            val probed = probeCapabilities(wm)
            if (probed.source != "fallback") {
                cachedCapabilities = probed
            }
            return probed
        }
    }

    private fun probeCapabilities(wm: WifiManager): HardwareCapabilities {
        val wm5g = runCatching { wm.is5GHzBandSupported }.getOrDefault(false)
        val wm6g = runCatching { wm.is6GHzBandSupported }.getOrDefault(false)
        val wmBridged = runCatching {
            wm.javaClass.getMethod("isBridgedApConcurrencySupported").invoke(wm) as Boolean
        }.getOrDefault(false)
        val wmWifi6 = runCatching {
            wm.isWifiStandardSupported(ScanResult.WIFI_STANDARD_11AX)
        }.getOrDefault(false)

        val callbackChannels = probeSoftApChannelsViaCallback(wm)
        val channelProbe = callbackChannels ?: probeSoftApChannelsViaDumpsys()

        return if (channelProbe != null) {
            HardwareCapabilities(
                supports24Ghz = channelProbe.ch24.isNotEmpty() || true,
                supports5Ghz = wm5g && channelProbe.ch5.isNotEmpty(),
                supports6Ghz = wm6g && channelProbe.softAp6gSupported && channelProbe.ch6.isNotEmpty(),
                supportsBridgedAp = wmBridged,
                supportsWifi6 = wmWifi6 || channelProbe.softApWifi6Supported,
                channels24gCount = channelProbe.ch24.size,
                channels5gCount = channelProbe.ch5.size,
                channels6gCount = channelProbe.ch6.size,
                source = channelProbe.source,
            )
        } else {
            HardwareCapabilities(
                supports24Ghz = true,
                supports5Ghz = wm5g,
                supports6Ghz = wm6g,
                supportsBridgedAp = wmBridged,
                supportsWifi6 = wmWifi6,
                channels24gCount = -1,
                channels5gCount = -1,
                channels6gCount = -1,
                source = "fallback",
            )
        }
    }

    private data class ChannelProbe(
        val ch24: IntArray,
        val ch5: IntArray,
        val ch6: IntArray,
        val softApWifi6Supported: Boolean,
        val softAp6gSupported: Boolean,
        val source: String,
    )

    private fun probeSoftApChannelsViaCallback(wm: WifiManager): ChannelProbe? {
        return try {
            val cbInterface = Class.forName("android.net.wifi.WifiManager\$SoftApCallback")
            val latch = CountDownLatch(1)
            var result: ChannelProbe? = null

            val proxy = Proxy.newProxyInstance(
                cbInterface.classLoader,
                arrayOf(cbInterface),
            ) { proxyObj, method, args ->
                when (method.name) {
                    "equals" -> return@newProxyInstance proxyObj === args?.firstOrNull()
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxyObj)
                    "toString" -> return@newProxyInstance "HotspotCapabilityCallback"
                    "onCapabilityChanged" -> {
                        val cap = args?.firstOrNull()
                        if (cap != null) {
                            val getList = cap.javaClass.getMethod("getSupportedChannelList", Int::class.javaPrimitiveType)
                            val ch24 = runCatching { getList.invoke(cap, BAND_2GHZ) as? IntArray }.getOrNull() ?: intArrayOf()
                            val ch5 = runCatching { getList.invoke(cap, BAND_5GHZ) as? IntArray }.getOrNull() ?: intArrayOf()
                            val ch6 = runCatching { getList.invoke(cap, BAND_6GHZ) as? IntArray }.getOrNull() ?: intArrayOf()
                            val areSupported = runCatching {
                                cap.javaClass.getMethod("areFeaturesSupported", Long::class.javaPrimitiveType)
                            }.getOrNull()
                            val softApWifi6 = if (areSupported != null) {
                                runCatching {
                                    areSupported.invoke(cap, SOFTAP_FEATURE_IEEE80211_AX) as Boolean
                                }.getOrDefault(false)
                            } else {
                                false
                            }
                            val softAp6g = if (areSupported != null) {
                                runCatching {
                                    areSupported.invoke(cap, SOFTAP_FEATURE_BAND_6G_SUPPORTED) as Boolean
                                }.getOrDefault(false)
                            } else {
                                ch6.isNotEmpty()
                            }
                            result = ChannelProbe(
                                ch24 = ch24,
                                ch5 = ch5,
                                ch6 = ch6,
                                softApWifi6Supported = softApWifi6,
                                softAp6gSupported = softAp6g,
                                source = "softApCallback",
                            )
                            latch.countDown()
                        }
                    }
                }
                null
            }

            val register = wm.javaClass.getMethod("registerSoftApCallback", Executor::class.java, cbInterface)
            val unregister = wm.javaClass.getMethod("unregisterSoftApCallback", cbInterface)
            val directExecutor = Executor { runnable -> runnable.run() }

            register.invoke(wm, directExecutor, proxy)
            try {
                latch.await(700L, TimeUnit.MILLISECONDS)
            } finally {
                runCatching { unregister.invoke(wm, proxy) }
            }
            result
        } catch (_: Throwable) {
            null
        }
    }

    private fun probeSoftApChannelsViaDumpsys(): ChannelProbe? {
        return try {
            val process = ProcessBuilder("/system/bin/sh", "-c", "dumpsys wifi | grep -m 1 'mCurrentSoftApCapability'")
                .redirectErrorStream(true)
                .start()
            val line = process.inputStream.bufferedReader().readText()
            process.waitFor(1500L, TimeUnit.MILLISECONDS)
            if (!line.contains("SupportedChannelListIn")) return null

            val ch24 = parseChannelList(line, "SupportedChannelListIn24g")
            val ch5 = parseChannelList(line, "SupportedChannelListIn5g")
            val ch6 = parseChannelList(line, "SupportedChannelListIn6g")
            val features = Regex("""SupportedFeatures=(\d+)""").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val softApWifi6 = (features and SOFTAP_FEATURE_IEEE80211_AX) != 0L
            val softAp6g = (features and SOFTAP_FEATURE_BAND_6G_SUPPORTED) != 0L
            ChannelProbe(
                ch24 = ch24,
                ch5 = ch5,
                ch6 = ch6,
                softApWifi6Supported = softApWifi6,
                softAp6gSupported = softAp6g,
                source = "dumpsys",
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseChannelList(text: String, key: String): IntArray {
        val regex = Regex("""$key\[([^\]]*)]""")
        val match = regex.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (match.isEmpty()) return intArrayOf()
        return match.split(',').mapNotNull { it.trim().toIntOrNull() }.toIntArray()
    }

    @SuppressLint("PrivateApi")
    private fun obtainShellContext(): Context {
        cachedShellContext?.let { return it }
        synchronized(contextLock) {
            cachedShellContext?.let { return it }
            val mainLooper = Looper.getMainLooper()
            val ctx = if (Looper.myLooper() != null && Looper.myLooper() == mainLooper) {
                createShellContextOnCurrentThread()
            } else if (mainLooper != null) {
                val latch = CountDownLatch(1)
                var result: Context? = null
                var error: Throwable? = null
                Handler(mainLooper).post {
                    try {
                        result = createShellContextOnCurrentThread()
                    } catch (t: Throwable) {
                        error = t
                    } finally {
                        latch.countDown()
                    }
                }
                if (!latch.await(5000L, TimeUnit.MILLISECONDS)) {
                    throw IllegalStateException("Timed out creating com.android.shell Context on main looper")
                }
                error?.let { throw it }
                result ?: throw IllegalStateException("createShellContextOnCurrentThread returned null")
            } else {
                @Suppress("DEPRECATION")
                runCatching { Looper.prepareMainLooper() }
                createShellContextOnCurrentThread()
            }
            cachedShellContext = ctx
            return ctx
        }
    }

    @SuppressLint("PrivateApi")
    private fun createShellContextOnCurrentThread(): Context {
        val atClass = Class.forName("android.app.ActivityThread")
        val currentAt = atClass.getMethod("currentActivityThread").invoke(null)
            ?: atClass.getMethod("systemMain").invoke(null)
        val systemContext = atClass.getMethod("getSystemContext").invoke(currentAt) as Context
        val pkgContext = try {
            systemContext.createPackageContext(
                SHELL_PACKAGE,
                Context.CONTEXT_IGNORE_SECURITY or Context.CONTEXT_INCLUDE_CODE,
            )
        } catch (_: Throwable) {
            systemContext.createPackageContext(SHELL_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
        }
        patchContextIdentity(pkgContext)
        initNotes.append("opPkg=").append(runCatching { pkgContext.opPackageName }.getOrDefault("?")).append("; ")
        return pkgContext
    }

    @SuppressLint("PrivateApi")
    private fun patchContextIdentity(context: Context) {
        setFieldIfPresent(context, "mOpPackageName", SHELL_PACKAGE)
        runCatching {
            val uid = Process.myUid()
            val attrSource = AttributionSource.Builder(uid)
                .setPackageName(SHELL_PACKAGE)
                .build()
            setFieldIfPresent(context, "mAttributionSource", attrSource)
        }
    }

    private fun setFieldIfPresent(target: Any, fieldName: String, value: Any?) {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val field = cls.getDeclaredField(fieldName)
                field.isAccessible = true
                field.set(target, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            } catch (_: Throwable) {
                return
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun getIWifiManager(wm: WifiManager): Any {
        cachedIWifiManager?.let { return it }
        synchronized(contextLock) {
            cachedIWifiManager?.let { return it }
            val svc = runCatching {
                val smClass = Class.forName("android.os.ServiceManager")
                val binder = smClass.getMethod("getService", String::class.java).invoke(null, Context.WIFI_SERVICE) as? IBinder
                if (binder != null) {
                    val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
                    stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                } else {
                    null
                }
            }.getOrNull() ?: run {
                val field = wm.javaClass.getDeclaredField("mService").apply { isAccessible = true }
                field.get(wm)
            } ?: throw IllegalStateException("Unable to obtain IWifiManager binder")
            cachedIWifiManager = svc
            return svc
        }
    }

    private fun getWifiManager(context: Context): WifiManager {
        cachedWifiManager?.let { return it }
        synchronized(contextLock) {
            cachedWifiManager?.let { return it }
            val wm = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: throw IllegalStateException("WifiManager service is null for ${context.opPackageName}")
            cachedWifiManager = wm
            return wm
        }
    }

    private fun getTetheringManager(context: Context): Any {
        cachedTetheringManager?.let { return it }
        synchronized(contextLock) {
            cachedTetheringManager?.let { return it }
            val tm = context.getSystemService("tethering")
                ?: throw IllegalStateException("TetheringManager service ('tethering') is null for ${context.opPackageName}")
            runCatching {
                val field = tm.javaClass.getDeclaredField("mContext").apply { isAccessible = true }
                val tmCtx = field.get(tm) as? Context
                if (tmCtx != null) {
                    patchContextIdentity(tmCtx)
                    initNotes.append("tmOpPkg=").append(tmCtx.opPackageName).append("; ")
                }
            }
            cachedTetheringManager = tm
            return tm
        }
    }

    private data class ApSnapshot(
        val enabled: Boolean,
        val wifiApState: Int,
        val band: Int,
        val bands: IntArray,
        val channelCount: Int,
        val wifi6: Boolean,
        val activePreset: Int,
        val ssid: String,
        val securityType: Int,
        val tetheredIfaces: List<String>,
        val rawConfig: Any,
    )

    private data class AppliedPreset(
        val label: String,
        val wifi6: Boolean,
    )

    private fun readApState(wm: WifiManager, tm: Any, caps: HardwareCapabilities): ApSnapshot {
        val wifiApState = readWifiApState(wm)

        val tetheredIfaces = runCatching {
            @Suppress("UNCHECKED_CAST")
            (tm.javaClass.getMethod("getTetheredIfaces").invoke(tm) as? Array<String>)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val config = wm.javaClass.getMethod("getSoftApConfiguration").invoke(wm)
            ?: throw IllegalStateException("WifiManager.getSoftApConfiguration() returned null")

        val bands = runCatching {
            config.javaClass.getMethod("getBands").invoke(config) as IntArray
        }.getOrDefault(intArrayOf())

        val channels = runCatching {
            config.javaClass.getMethod("getChannels").invoke(config) as? SparseIntArray
        }.getOrNull()

        val channelCount = channels?.size() ?: bands.size
        val singleBand = when {
            channels != null && channels.size() == 1 -> channels.keyAt(0)
            channels != null && channels.size() >= 2 -> channels.keyAt(0)
            bands.isNotEmpty() -> bands[0]
            else -> runCatching { config.javaClass.getMethod("getBand").invoke(config) as Int }.getOrDefault(-1)
        }

        val wifi6 = runCatching {
            config.javaClass.getMethod("isIeee80211axEnabled").invoke(config) as Boolean
        }.getOrDefault(false)

        val ssid = runCatching {
            val s = config.javaClass.getMethod("getSsid").invoke(config) as? String
            if (!s.isNullOrEmpty()) s else config.javaClass.getMethod("getWifiSsid").invoke(config)?.toString().orEmpty()
        }.getOrDefault("")

        val securityType = runCatching {
            config.javaClass.getMethod("getSecurityType").invoke(config) as Int
        }.getOrDefault(-1)

        // Strictly enabled only when WIFI_AP_STATE_ENABLED (13)
        val effectiveEnabled = wifiApState == WIFI_AP_STATE_ENABLED
        val activePreset = when {
            !effectiveEnabled -> 0
            channelCount >= 2 -> PRESET_DUAL_BAND
            singleBand == BAND_2GHZ -> PRESET_24GHZ
            else -> PRESET_5GHZ_WIFI6
        }

        return ApSnapshot(
            enabled = effectiveEnabled,
            wifiApState = wifiApState,
            band = singleBand,
            bands = bands,
            channelCount = channelCount,
            wifi6 = wifi6,
            activePreset = activePreset,
            ssid = ssid,
            securityType = securityType,
            tetheredIfaces = tetheredIfaces,
            rawConfig = config,
        )
    }

    private fun applySoftApPreset(
        wm: WifiManager,
        currentConfig: Any,
        preset: Int,
        caps: HardwareCapabilities,
    ): AppliedPreset {
        val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val configClass = Class.forName("android.net.wifi.SoftApConfiguration")
        val builderCtor = builderClass.getConstructor(configClass)
        val setBandMethod = builderClass.getMethod("setBand", Int::class.javaPrimitiveType)
        val setBandsMethod = builderClass.getMethod("setBands", IntArray::class.java)
        val setAxMethod = builderClass.getMethod("setIeee80211axEnabled", Boolean::class.javaPrimitiveType)
        val buildMethod = builderClass.getMethod("build")
        val iWifiManager = getIWifiManager(wm)
        val setSoftApConfigMethod = iWifiManager.javaClass.getMethod(
            "setSoftApConfiguration",
            configClass,
            String::class.java,
        )

        if (preset == PRESET_24GHZ) {
            val builder = builderCtor.newInstance(currentConfig)
            setBandMethod.invoke(builder, BAND_2GHZ)
            if (caps.supportsWifi6) {
                setAxMethod.invoke(builder, false)
            }
            val updated = buildMethod.invoke(builder)
            val ok = setSoftApConfigMethod.invoke(iWifiManager, updated, SHELL_PACKAGE) as Boolean
            if (!ok) {
                throw IllegalStateException("IWifiManager.setSoftApConfiguration(band=1, $SHELL_PACKAGE) returned false")
            }
            return AppliedPreset(label = "band=1", wifi6 = false)
        }

        if (preset == PRESET_DUAL_BAND) {
            val builder = builderCtor.newInstance(currentConfig)
            setBandsMethod.invoke(builder, intArrayOf(BAND_2GHZ, BAND_5GHZ))
            if (caps.supportsWifi6) {
                setAxMethod.invoke(builder, true)
            }
            val updated = buildMethod.invoke(builder)
            val ok = setSoftApConfigMethod.invoke(iWifiManager, updated, SHELL_PACKAGE) as Boolean
            if (!ok) {
                throw IllegalStateException("IWifiManager.setSoftApConfiguration(bands=[1,2], $SHELL_PACKAGE) returned false")
            }
            return AppliedPreset(label = "bands=[1,2]", wifi6 = caps.supportsWifi6)
        }

        // Preset 2: prefer band=3 (2.4 + 5 GHz, matches device {3=0} config); fallback to band=2 (5 GHz only)
        var lastFailure: Throwable? = null
        for (candidateBand in intArrayOf(BAND_2GHZ_5GHZ, BAND_5GHZ)) {
            try {
                val builder = builderCtor.newInstance(currentConfig)
                setBandMethod.invoke(builder, candidateBand)
                if (caps.supportsWifi6) {
                    setAxMethod.invoke(builder, true)
                }
                val updated = buildMethod.invoke(builder)
                val ok = setSoftApConfigMethod.invoke(iWifiManager, updated, SHELL_PACKAGE) as Boolean
                if (ok) {
                    return AppliedPreset(label = "band=$candidateBand", wifi6 = caps.supportsWifi6)
                }
                lastFailure = IllegalStateException(
                    "IWifiManager.setSoftApConfiguration(band=$candidateBand, $SHELL_PACKAGE) returned false",
                )
            } catch (t: Throwable) {
                lastFailure = unwrap(t)
            }
        }
        throw lastFailure ?: IllegalStateException("Failed to apply preset 2 SoftApConfiguration")
    }

    private fun startWifiTethering(tm: Any): String {
        val callbackInterface = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val latch = CountDownLatch(1)
        var callbackOutcome = "pending"

        val proxy = Proxy.newProxyInstance(
            callbackInterface.classLoader,
            arrayOf(callbackInterface),
        ) { proxyObj, method, args ->
            when (method.name) {
                "equals" -> return@newProxyInstance proxyObj === args?.firstOrNull()
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxyObj)
                "toString" -> return@newProxyInstance "StartTetheringCallback"
                "onTetheringStarted" -> {
                    callbackOutcome = "started"
                    latch.countDown()
                }
                "onTetheringFailed" -> {
                    val code = args?.firstOrNull() as? Int ?: -1
                    callbackOutcome = "failed(error=$code)"
                    latch.countDown()
                }
            }
            null
        }

        val startMethod = tm.javaClass.getMethod(
            "startTethering",
            Int::class.javaPrimitiveType,
            Executor::class.java,
            callbackInterface,
        )
        val directExecutor = Executor { runnable -> runnable.run() }
        startMethod.invoke(tm, TETHERING_WIFI, directExecutor, proxy)

        val completed = latch.await(8000L, TimeUnit.MILLISECONDS)
        return if (completed) callbackOutcome else "timeout_waiting_for_callback"
    }

    private fun stopWifiTethering(wm: WifiManager, tm: Any, timeoutMs: Long = 4000L): Int {
        val stopMethod = tm.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType)
        stopMethod.invoke(tm, TETHERING_WIFI)
        return waitForApState(wm, targetState = WIFI_AP_STATE_DISABLED, timeoutMs = timeoutMs)
    }

    private fun readWifiApState(wm: WifiManager): Int {
        return runCatching {
            wm.javaClass.getMethod("getWifiApState").invoke(wm) as Int
        }.getOrDefault(-1)
    }

    private fun waitForApState(wm: WifiManager, targetState: Int, timeoutMs: Long): Int {
        val deadline = System.currentTimeMillis() + timeoutMs
        var state = readWifiApState(wm)
        while (true) {
            if (state == targetState || state == WIFI_AP_STATE_FAILED || System.currentTimeMillis() >= deadline) {
                return state
            }
            Thread.sleep(150L)
            state = readWifiApState(wm)
        }
    }

    private fun buildStatusJson(
        wm: WifiManager,
        tm: Any,
        caps: HardwareCapabilities,
        action: String,
        note: String,
    ): JSONObject {
        val snap = readApState(wm, tm, caps)
        return JSONObject().apply {
            put("ok", true)
            put("action", action)
            put("enabled", snap.enabled)
            put("activePreset", snap.activePreset)
            put("wifiApState", snap.wifiApState)
            put("band", snap.band)
            put("bandLabel", if (snap.channelCount >= 2) "Dual Band (2.4 + 5 GHz)" else bandToLabel(snap.band))
            put("bands", JSONArray(snap.bands.toList()))
            put("channelCount", snap.channelCount)
            put("wifi6", snap.wifi6)
            put("ssid", snap.ssid)
            put("securityType", snap.securityType)
            put("tetheredIfaces", JSONArray(snap.tetheredIfaces))
            put("capabilities", caps.toJson())
            if (note.isNotEmpty()) put("note", note)
            put("error", JSONObject.NULL)
        }
    }

    private fun errorJson(where: String, t: Throwable): JSONObject {
        val root = unwrap(t)
        return JSONObject().apply {
            put("ok", false)
            put("action", where)
            put("enabled", false)
            put("activePreset", 0)
            put("band", -1)
            put("wifi6", false)
            put("ssid", "")
            if (initNotes.isNotEmpty()) put("note", initNotes.toString().trim())
            put("error", "${root.javaClass.name}: ${root.message}\n${root.stackTraceToString()}")
        }
    }

    private fun unwrap(t: Throwable): Throwable {
        return if (t is InvocationTargetException && t.targetException != null) {
            t.targetException
        } else {
            t
        }
    }

    private fun bandToLabel(band: Int): String = when (band) {
        BAND_2GHZ -> "2.4 GHz (1)"
        BAND_5GHZ -> "5 GHz (2)"
        BAND_2GHZ_5GHZ -> "2.4 + 5 GHz (3)"
        BAND_6GHZ -> "6 GHz (4)"
        else -> "Band $band"
    }

    companion object {
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val APP_PACKAGE = "com.syp.hotspottiles"
        private const val APP_UPDATE_RECEIVER = "com.syp.hotspottiles.HotspotUpdateReceiver"
        private const val ACTION_HOTSPOT_STATE_CHANGED = "com.syp.hotspottiles.ACTION_HOTSPOT_STATE_CHANGED"
        private const val TETHERING_WIFI = 0
        private const val PRESET_24GHZ = 1
        private const val PRESET_5GHZ_WIFI6 = 2
        private const val PRESET_DUAL_BAND = 3
        private const val BAND_2GHZ = 1
        private const val BAND_5GHZ = 2
        private const val BAND_2GHZ_5GHZ = 3
        private const val BAND_6GHZ = 4
        private const val WIFI_AP_STATE_DISABLING = 10
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_ENABLING = 12
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val WIFI_AP_STATE_FAILED = 14
        private const val SOFTAP_FEATURE_IEEE80211_AX = 16L
        private const val SOFTAP_FEATURE_BAND_6G_SUPPORTED = 128L
    }
}
