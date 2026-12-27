package com.syp.hotspottiles

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class AdbResult(
    val ok: Boolean,
    val message: String,
    val needsPairing: Boolean = false,
)

data class DiscoveredEndpoint(
    val host: String,
    val port: Int,
)

object WirelessAdbManager {

    private const val PREFS_NAME = "hotspot_tiles_prefs"
    private const val KEY_PAIRED = "adb_paired"
    private const val KEY_GUIDE_DISMISSED = "setup_guide_dismissed"
    private const val PRIVATE_KEY_FILE = "adb_private.pk8"
    private const val CERT_FILE = "adb_cert.der"

    private const val SERVICE_PAIRING = "_adb-tls-pairing._tcp"
    private const val SERVICE_CONNECT = "_adb-tls-connect._tcp"
    private const val LOCALHOST = "127.0.0.1"
    private const val LEGACY_TCPIP_PORT = 5555

    const val PAIRING_CHANNEL_ID = "wireless_adb_pairing"
    const val PAIRING_NOTIFICATION_ID = 2401
    const val KEY_PAIRING_CODE = "pairing_code_input"
    const val ACTION_PAIRING_REPLY = "com.syp.hotspottiles.ACTION_PAIRING_REPLY"
    const val ACTION_STATUS_CHANGED = "com.syp.hotspottiles.ACTION_STATUS_CHANGED"

    private const val START_DAEMON_SCRIPT =
        "pm grant com.syp.hotspottiles android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true; " +
            "pkill -f 'com.syp.hotspottiles.[H]otspotDaemon' 2>/dev/null || true; " +
            "sleep 0.3; " +
            "APK=\$(pm path com.syp.hotspottiles | head -n1 | tr -d '\\r' | cut -d: -f2); " +
            "nohup env CLASSPATH=\"\$APK\" app_process / com.syp.hotspottiles.HotspotDaemon " +
            ">/data/local/tmp/hotspot_daemon.log 2>&1 </dev/null & " +
            "sleep 0.5; echo STARTED"

    private val managerLock = Any()

    // Persistent daemon executor so NsdManager late callbacks on ConnectivityThread never throw RejectedExecutionException.
    private val nsdExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "HotspotNsd").apply { isDaemon = true }
    }

    @Volatile
    private var cachedManager: AppAdbConnectionManager? = null

    fun isPaired(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PAIRED, false)

    fun setPaired(context: Context, paired: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAIRED, paired).apply()
    }

    fun isSetupGuideDismissed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GUIDE_DISMISSED, false)

    fun setSetupGuideDismissed(context: Context, dismissed: Boolean) {
        prefs(context).edit().putBoolean(KEY_GUIDE_DISMISSED, dismissed).apply()
    }

    fun hasWriteSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun pair(context: Context, rawCode: String, explicitPort: Int? = null): AdbResult {
        val appCtx = context.applicationContext
        val cleanCode = rawCode.filter { it.isDigit() }
        if (cleanCode.length != 6) {
            return AdbResult(ok = false, message = "Enter a valid 6-digit pairing code.")
        }

        val endpoint = if (explicitPort != null && explicitPort in 1..65535) {
            DiscoveredEndpoint(LOCALHOST, explicitPort)
        } else {
            discoverServiceEndpoint(appCtx, SERVICE_PAIRING, 4500L)
                ?: return AdbResult(
                    ok = false,
                    message = "Could not discover pairing port via mDNS. Keep the 'Pair device with pairing code' dialog open or enter code:port manually.",
                )
        }

        return try {
            val manager = getConnectionManager(appCtx)
            val hostsToTry = buildList {
                add(LOCALHOST)
                if (endpoint.host != LOCALHOST && endpoint.host.isNotBlank()) add(endpoint.host)
            }
            var paired = false
            var lastError: Throwable? = null
            for (host in hostsToTry) {
                try {
                    paired = manager.pair(host, endpoint.port, cleanCode)
                    if (paired) break
                } catch (t: Throwable) {
                    lastError = t
                }
            }

            if (paired) {
                setPaired(appCtx, true)
                AdbResult(ok = true, message = "Paired successfully on port ${endpoint.port}.")
            } else {
                val detail = lastError?.let { ": ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
                AdbResult(ok = false, message = "Pairing failed on port ${endpoint.port}$detail")
            }
        } catch (t: Throwable) {
            AdbResult(ok = false, message = "Pairing error: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    fun startDaemon(context: Context): AdbResult {
        val appCtx = context.applicationContext
        if (HotspotClient.isDaemonReachable()) {
            return AdbResult(ok = true, message = "Service is already running.")
        }

        val canToggleAdbWifi = hasWriteSecureSettings(appCtx)
        var enabledAdbWifiByUs = false
        var manager: AppAdbConnectionManager? = null

        return try {
            manager = getConnectionManager(appCtx)

            // Fast path: if loopback ADB tcpip (127.0.0.1:5555) is already open, connect immediately without mDNS.
            var connected: AdbResult? = null
            if (isTcpPortOpen(LOCALHOST, LEGACY_TCPIP_PORT, 350)) {
                val direct = try {
                    if (manager.connect(LOCALHOST, LEGACY_TCPIP_PORT)) {
                        AdbResult(ok = true, message = "Connected to $LOCALHOST:$LEGACY_TCPIP_PORT")
                    } else {
                        null
                    }
                } catch (_: AdbPairingRequiredException) {
                    null
                } catch (_: Throwable) {
                    null
                }
                if (direct != null) {
                    connected = direct
                }
            }

            if (connected == null) {
                if (canToggleAdbWifi) {
                    val alreadyEnabled = runCatching {
                        Settings.Global.getInt(appCtx.contentResolver, "adb_wifi_enabled", 0) == 1
                    }.getOrDefault(false)
                    if (!alreadyEnabled) {
                        val ok = runCatching {
                            Settings.Global.putInt(appCtx.contentResolver, "adb_wifi_enabled", 1)
                        }.getOrDefault(false)
                        if (ok) {
                            enabledAdbWifiByUs = true
                            Thread.sleep(900L)
                        }
                    }
                }
                connected = connectToLocalAdb(appCtx, manager)
            }

            if (!connected.ok) {
                return connected
            }

            val shellOutput = runShellCommand(manager, START_DAEMON_SCRIPT)
            val started = waitForDaemon(5000L)
            if (started) {
                setPaired(appCtx, true)
                AdbResult(ok = true, message = "Service started (uid=2000).")
            } else {
                val detail = shellOutput.trim().take(240).ifEmpty { "no shell output" }
                AdbResult(ok = false, message = "Daemon did not respond on 127.0.0.1:${HotspotClient.DAEMON_PORT} ($detail)")
            }
        } catch (e: AdbPairingRequiredException) {
            setPaired(appCtx, false)
            AdbResult(ok = false, message = "Wireless ADB pairing required: ${e.message}", needsPairing = true)
        } catch (t: Throwable) {
            AdbResult(ok = false, message = "Start failed: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { manager?.disconnect() }
            if (enabledAdbWifiByUs) {
                runCatching {
                    Settings.Global.putInt(appCtx.contentResolver, "adb_wifi_enabled", 0)
                }
            }
        }
    }

    private fun isTcpPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun connectToLocalAdb(context: Context, manager: AppAdbConnectionManager): AdbResult {
        val tlsEndpoint = discoverServiceEndpoint(context, SERVICE_CONNECT, 3500L)
        val candidates = buildList {
            if (tlsEndpoint != null) {
                add(DiscoveredEndpoint(LOCALHOST, tlsEndpoint.port))
                if (tlsEndpoint.host != LOCALHOST && tlsEndpoint.host.isNotBlank()) {
                    add(tlsEndpoint)
                }
            }
            add(DiscoveredEndpoint(LOCALHOST, LEGACY_TCPIP_PORT))
        }

        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                if (manager.connect(candidate.host, candidate.port)) {
                    return AdbResult(ok = true, message = "Connected to ${candidate.host}:${candidate.port}")
                }
            } catch (e: AdbPairingRequiredException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
            }
        }

        val hint = if (hasWriteSecureSettings(context)) {
            "Could not reach Wireless ADB or 127.0.0.1:5555. Make sure Wi-Fi is connected for Wireless Debugging or pair again."
        } else {
            "Could not reach Wireless ADB or 127.0.0.1:5555. Enable Wireless Debugging in Developer Options (or pair once)."
        }
        val errSuffix = lastError?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()
        return AdbResult(ok = false, message = hint + errSuffix)
    }

    private fun runShellCommand(manager: AppAdbConnectionManager, command: String): String {
        manager.openStream("shell:$command").use { stream ->
            val input = stream.openInputStream()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                out.write(buf, 0, read)
            }
            return out.toString(StandardCharsets.UTF_8.name())
        }
    }

    private fun waitForDaemon(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (HotspotClient.isDaemonReachable()) return true
            Thread.sleep(250L)
        }
        return false
    }

    fun startPairingWorkflow(context: Context) {
        postPairingNotification(context)
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(devIntent)
            true
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    fun ensurePairingChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            PAIRING_CHANNEL_ID,
            "Wireless Debugging Pairing",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Enter the 6-digit Wireless Debugging pairing code directly from the notification shade."
        }
        nm.createNotificationChannel(channel)
    }

    fun postPairingNotification(
        context: Context,
        statusText: String = "Open Pair device with pairing code, then reply with the 6-digit code (or code:port).",
        includeInput: Boolean = true,
    ) {
        ensurePairingChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val openAppIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, PAIRING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_hotspot_5)
            .setContentTitle("HotspotTiles Wireless Pairing")
            .setContentText(statusText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(statusText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppIntent)
            .setOngoing(includeInput)
            .setAutoCancel(!includeInput)

        if (includeInput) {
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel("Enter 6-digit pairing code")
                .build()
            val replyIntent = Intent(context, PairingReplyReceiver::class.java).apply {
                action = ACTION_PAIRING_REPLY
            }
            val replyPendingIntent = PendingIntent.getBroadcast(
                context,
                11,
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            val action = NotificationCompat.Action.Builder(
                R.drawable.ic_tile_hotspot_5,
                "Enter Code",
                replyPendingIntent,
            )
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .build()
            builder.addAction(action)
        }

        runCatching { nm.notify(PAIRING_NOTIFICATION_ID, builder.build()) }
    }

    fun cancelPairingNotification(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(PAIRING_NOTIFICATION_ID) }
    }

    private fun discoverServiceEndpoint(
        context: Context,
        serviceType: String,
        timeoutMs: Long,
    ): DiscoveredEndpoint? {
        val nsdManager = context.getSystemService(NsdManager::class.java) ?: return null
        val latch = CountDownLatch(1)
        val resolving = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val resolvedRef = AtomicReference<DiscoveredEndpoint?>(null)

        var infoCallback: NsdManager.ServiceInfoCallback? = null

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (finished.compareAndSet(false, true)) {
                    latch.countDown()
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (finished.get() || !resolving.compareAndSet(false, true)) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                            if (finished.compareAndSet(false, true)) {
                                latch.countDown()
                            }
                        }

                        override fun onServiceUpdated(updated: NsdServiceInfo) {
                            if (finished.get()) return
                            val host = updated.hostAddresses.firstOrNull()?.hostAddress ?: LOCALHOST
                            if (updated.port > 0) {
                                if (finished.compareAndSet(false, true)) {
                                    resolvedRef.compareAndSet(null, DiscoveredEndpoint(host, updated.port))
                                    latch.countDown()
                                }
                            }
                        }

                        override fun onServiceLost() = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                    infoCallback = cb
                    runCatching { nsdManager.registerServiceInfoCallback(serviceInfo, nsdExecutor, cb) }
                        .onFailure {
                            if (finished.compareAndSet(false, true)) {
                                latch.countDown()
                            }
                        }
                } else {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                if (finished.compareAndSet(false, true)) {
                                    latch.countDown()
                                }
                            }

                            override fun onServiceResolved(resolved: NsdServiceInfo) {
                                if (finished.get()) return
                                @Suppress("DEPRECATION")
                                val host = resolved.host?.hostAddress ?: LOCALHOST
                                if (resolved.port > 0 && finished.compareAndSet(false, true)) {
                                    resolvedRef.compareAndSet(null, DiscoveredEndpoint(host, resolved.port))
                                    latch.countDown()
                                }
                            }
                        },
                    )
                }
            }
        }

        return try {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            resolvedRef.get()
        } catch (_: Throwable) {
            null
        } finally {
            finished.set(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                infoCallback?.let { cb ->
                    runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
                }
            }
            runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
        }
    }

    private fun getConnectionManager(context: Context): AppAdbConnectionManager {
        cachedManager?.let { return it }
        synchronized(managerLock) {
            cachedManager?.let { return it }
            val manager = AppAdbConnectionManager(context.applicationContext)
            cachedManager = manager
            return manager
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private class AppAdbConnectionManager(appContext: Context) : AbsAdbConnectionManager() {

        private val privateKey: PrivateKey
        private val certificate: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setHostAddress(LOCALHOST)
            setTimeout(15, TimeUnit.SECONDS)
            setThrowOnUnauthorised(true)

            val pair = loadOrCreateIdentity(appContext)
            privateKey = pair.first
            certificate = pair.second
        }

        override fun getPrivateKey(): PrivateKey = privateKey

        override fun getCertificate(): Certificate = certificate

        override fun getDeviceName(): String = "HotspotTiles@${Build.MODEL}"

        private fun loadOrCreateIdentity(context: Context): Pair<PrivateKey, Certificate> {
            val keyFile = File(context.filesDir, PRIVATE_KEY_FILE)
            val certFile = File(context.filesDir, CERT_FILE)

            if (keyFile.exists() && certFile.exists()) {
                val loaded = runCatching {
                    val keyBytes = keyFile.readBytes()
                    val certBytes = certFile.readBytes()
                    val kf = KeyFactory.getInstance("RSA")
                    val pk = kf.generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                    val cf = CertificateFactory.getInstance("X.509")
                    val cert = certBytes.inputStream().use { cf.generateCertificate(it) }
                    pk to cert
                }.getOrNull()
                if (loaded != null) return loaded
            }

            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048, SecureRandom())
            val kp = kpg.generateKeyPair()

            val notBefore = Date(System.currentTimeMillis() - 86_400_000L)
            val notAfter = Date(System.currentTimeMillis() + 10L * 365L * 86_400_000L)
            val owner = X500Name("CN=HotspotTiles")
            val algId = AlgorithmId.get("SHA256withRSA")

            val extensions = CertificateExtensions().apply {
                set(
                    SubjectKeyIdentifierExtension.NAME,
                    SubjectKeyIdentifierExtension(KeyIdentifier(kp.public).identifier),
                )
            }

            val info = X509CertInfo().apply {
                set(X509CertInfo.VERSION, CertificateVersion(CertificateVersion.V3))
                set(X509CertInfo.SERIAL_NUMBER, CertificateSerialNumber(SecureRandom().nextInt() and Int.MAX_VALUE))
                set(X509CertInfo.ALGORITHM_ID, CertificateAlgorithmId(algId))
                set(X509CertInfo.SUBJECT, CertificateSubjectName(owner))
                set(X509CertInfo.ISSUER, CertificateIssuerName(owner))
                set(X509CertInfo.VALIDITY, CertificateValidity(notBefore, notAfter))
                set(X509CertInfo.KEY, CertificateX509Key(kp.public))
                set(X509CertInfo.EXTENSIONS, extensions)
            }

            val x509 = X509CertImpl(info)
            x509.sign(kp.private, "SHA256withRSA")

            keyFile.writeBytes(kp.private.encoded)
            certFile.writeBytes(x509.encoded)
            return kp.private to x509
        }
    }
}
