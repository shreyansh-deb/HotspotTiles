package com.syp.hotspottiles

import android.Manifest
import android.app.StatusBarManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.Icon
import android.os.Bundle
import android.service.quicksettings.TileService
import android.text.InputType
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var contentColumn: ViewGroup
    private lateinit var pillService: View
    private lateinit var viewStatusDot: View
    private lateinit var tvServicePill: TextView
    private lateinit var cardServiceBanner: MaterialCardView
    private lateinit var tvServiceTitle: TextView
    private lateinit var tvServiceSubtitle: TextView
    private lateinit var btnPrimaryService: MaterialButton
    private lateinit var btnSecondaryPair: MaterialButton
    private lateinit var cardSetupGuide: View
    private lateinit var btnDismissGuide: MaterialButton
    private lateinit var btnHelp: ImageButton
    private lateinit var hsvCapabilities: View
    private lateinit var rowCapabilities: LinearLayout

    private lateinit var tvSsid: TextView
    private lateinit var pillHotspot: View
    private lateinit var viewHotspotDot: View
    private lateinit var tvHotspotPill: TextView
    private lateinit var tvBand: TextView
    private lateinit var tvWifi6Value: TextView
    private lateinit var tvErrorBrief: TextView

    private lateinit var btnToggle24: LinearLayout
    private lateinit var ivPreset24: ImageView
    private lateinit var dotPreset24: View
    private lateinit var tvPreset24Title: TextView
    private lateinit var tvPreset24Sub: TextView

    private lateinit var btnToggle5: LinearLayout
    private lateinit var ivPreset5: ImageView
    private lateinit var dotPreset5: View
    private lateinit var tvPreset5Title: TextView
    private lateinit var tvPreset5Sub: TextView

    private lateinit var btnToggleDual: LinearLayout
    private lateinit var ivPresetDual: ImageView
    private lateinit var dotPresetDual: View
    private lateinit var tvPresetDualTitle: TextView
    private lateinit var tvPresetDualSub: TextView

    private lateinit var tvSingleBandNote: TextView

    private lateinit var btnStopHotspot: MaterialButton
    private lateinit var btnAddTile24: MaterialButton
    private lateinit var btnAddTile5: MaterialButton
    private lateinit var btnAddTileDual: MaterialButton
    private lateinit var tvFooterMeta: TextView
    private lateinit var btnToggleLog: MaterialButton
    private lateinit var tvLog: TextView

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val logBuffer = StringBuilder()
    private var serviceBusy = false
    private var daemonOnline = false
    private var lastHotspotEnabled = false
    private var lastCapabilities: WifiCapabilities? = null
    private var logExpanded = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        appendLog("POST_NOTIFICATIONS granted=$granted")
        WirelessAdbManager.startPairingWorkflow(this)
    }

    private val statusChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WirelessAdbManager.ACTION_STATUS_CHANGED) {
                refreshStatus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val rootView = findViewById<View>(R.id.mainRoot)
        val baseLeft = rootView.paddingLeft
        val baseTop = rootView.paddingTop
        val baseRight = rootView.paddingRight
        val baseBottom = rootView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                baseLeft + insets.left,
                baseTop + insets.top,
                baseRight + insets.right,
                baseBottom + insets.bottom,
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)

        bindViews()
        wireActions()
        renderServiceState(online = false, animate = false)
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(
            statusChangedReceiver,
            IntentFilter(WirelessAdbManager.ACTION_STATUS_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onStop() {
        runCatching { unregisterReceiver(statusChangedReceiver) }
        super.onStop()
    }

    private fun bindViews() {
        contentColumn = findViewById(R.id.contentColumn)
        pillService = findViewById(R.id.pillService)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvServicePill = findViewById(R.id.tvServicePill)
        cardServiceBanner = findViewById(R.id.cardServiceBanner)
        tvServiceTitle = findViewById(R.id.tvServiceTitle)
        tvServiceSubtitle = findViewById(R.id.tvServiceSubtitle)
        btnPrimaryService = findViewById(R.id.btnPrimaryService)
        btnSecondaryPair = findViewById(R.id.btnSecondaryPair)
        cardSetupGuide = findViewById(R.id.cardSetupGuide)
        btnDismissGuide = findViewById(R.id.btnDismissGuide)
        btnHelp = findViewById(R.id.btnHelp)
        hsvCapabilities = findViewById(R.id.hsvCapabilities)
        rowCapabilities = findViewById(R.id.rowCapabilities)

        tvSsid = findViewById(R.id.tvSsid)
        pillHotspot = findViewById(R.id.pillHotspot)
        viewHotspotDot = findViewById(R.id.viewHotspotDot)
        tvHotspotPill = findViewById(R.id.tvHotspotPill)
        tvBand = findViewById(R.id.tvBand)
        tvWifi6Value = findViewById(R.id.tvWifi6Value)
        tvErrorBrief = findViewById(R.id.tvErrorBrief)

        btnToggle24 = findViewById(R.id.btnToggle24)
        ivPreset24 = findViewById(R.id.ivPreset24)
        dotPreset24 = findViewById(R.id.dotPreset24)
        tvPreset24Title = findViewById(R.id.tvPreset24Title)
        tvPreset24Sub = findViewById(R.id.tvPreset24Sub)

        btnToggle5 = findViewById(R.id.btnToggle5)
        ivPreset5 = findViewById(R.id.ivPreset5)
        dotPreset5 = findViewById(R.id.dotPreset5)
        tvPreset5Title = findViewById(R.id.tvPreset5Title)
        tvPreset5Sub = findViewById(R.id.tvPreset5Sub)

        btnToggleDual = findViewById(R.id.btnToggleDual)
        ivPresetDual = findViewById(R.id.ivPresetDual)
        dotPresetDual = findViewById(R.id.dotPresetDual)
        tvPresetDualTitle = findViewById(R.id.tvPresetDualTitle)
        tvPresetDualSub = findViewById(R.id.tvPresetDualSub)

        tvSingleBandNote = findViewById(R.id.tvSingleBandNote)

        btnStopHotspot = findViewById(R.id.btnStopHotspot)
        btnAddTile24 = findViewById(R.id.btnAddTile24)
        btnAddTile5 = findViewById(R.id.btnAddTile5)
        btnAddTileDual = findViewById(R.id.btnAddTileDual)
        tvFooterMeta = findViewById(R.id.tvFooterMeta)
        btnToggleLog = findViewById(R.id.btnToggleLog)
        tvLog = findViewById(R.id.tvLog)
    }

    private fun wireActions() {
        btnHelp.setOnClickListener { showHowToUseDialog() }
        btnDismissGuide.setOnClickListener {
            WirelessAdbManager.setSetupGuideDismissed(this, true)
            animateLayoutChange()
            cardSetupGuide.visibility = View.GONE
        }

        btnPrimaryService.setOnClickListener {
            if (WirelessAdbManager.isPaired(this)) {
                startServiceViaAdb()
            } else {
                launchPairingFlow()
            }
        }

        btnSecondaryPair.setOnClickListener {
            if (WirelessAdbManager.isPaired(this)) {
                launchPairingFlow()
            } else {
                showManualPairingDialog()
            }
        }

        btnToggle24.setOnClickListener {
            runDaemonAction("PRESET 1") { HotspotClient.togglePreset(HotspotStatus.PRESET_24GHZ) }
        }
        btnToggle5.setOnClickListener {
            runDaemonAction("PRESET 2") { HotspotClient.togglePreset(HotspotStatus.PRESET_5GHZ_WIFI6) }
        }
        btnToggleDual.setOnClickListener {
            runDaemonAction("PRESET 3") { HotspotClient.togglePreset(HotspotStatus.PRESET_DUAL_BAND) }
        }
        btnStopHotspot.setOnClickListener {
            runDaemonAction("STOP") { HotspotClient.stopHotspot() }
        }

        btnAddTile24.setOnClickListener {
            requestPinTile(
                Hotspot24TileService::class.java,
                getString(R.string.tile_24_label),
                R.drawable.ic_tile_hotspot_24,
            )
        }
        btnAddTile5.setOnClickListener {
            requestPinTile(
                Hotspot5TileService::class.java,
                getString(R.string.tile_5_label),
                R.drawable.ic_tile_hotspot_5,
            )
        }
        btnAddTileDual.setOnClickListener {
            requestPinTile(
                HotspotDualTileService::class.java,
                getString(R.string.tile_dual_label),
                R.drawable.ic_tile_hotspot_dual,
            )
        }

        btnToggleLog.setOnClickListener {
            logExpanded = !logExpanded
            animateLayoutChange()
            tvLog.visibility = if (logExpanded) View.VISIBLE else View.GONE
            btnToggleLog.text = getString(if (logExpanded) R.string.btn_hide_log else R.string.btn_show_log)
        }
    }

    private fun launchPairingFlow() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            WirelessAdbManager.startPairingWorkflow(this)
        }
    }

    private fun startServiceViaAdb() {
        if (serviceBusy) return
        serviceBusy = true
        btnPrimaryService.isEnabled = false
        btnPrimaryService.text = getString(R.string.btn_starting)
        tvServiceSubtitle.text = "Connecting over Wireless ADB…"
        appendLog("-> WirelessAdbManager.startDaemon()")

        HotspotClient.executor.execute {
            val result = WirelessAdbManager.startDaemon(applicationContext)
            runOnUiThread {
                serviceBusy = false
                btnPrimaryService.isEnabled = true
                appendLog("startDaemon: ok=${result.ok}, message=${result.message}")
                showFeedback(result.message)
                refreshStatus()
            }
        }
    }

    private fun showManualPairingDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * density).toInt(), pad, 0)
        }
        val etCode = EditText(this).apply {
            hint = "6-digit pairing code"
            inputType = InputType.TYPE_CLASS_NUMBER
            minHeight = (48 * density).toInt()
        }
        val etPort = EditText(this).apply {
            hint = "Pairing port (optional — auto via mDNS)"
            inputType = InputType.TYPE_CLASS_NUMBER
            minHeight = (48 * density).toInt()
        }
        container.addView(etCode)
        container.addView(etPort)

        MaterialAlertDialogBuilder(this)
            .setTitle("Pair Wireless Debugging")
            .setMessage("Keep Developer Options → Pair device with pairing code open, then enter the code shown.")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Pair") { _, _ ->
                val code = etCode.text?.toString().orEmpty().trim()
                val port = etPort.text?.toString().orEmpty().trim().toIntOrNull()
                runManualPair(code, port)
            }
            .show()
    }

    private fun runManualPair(code: String, port: Int?) {
        if (serviceBusy) return
        serviceBusy = true
        tvServiceSubtitle.text = "Pairing…"
        appendLog("-> WirelessAdbManager.pair(port=$port)")

        HotspotClient.executor.execute {
            val pairResult = WirelessAdbManager.pair(applicationContext, code, port)
            val startResult = if (pairResult.ok) WirelessAdbManager.startDaemon(applicationContext) else null
            runOnUiThread {
                serviceBusy = false
                appendLog("pair: ${pairResult.message}")
                startResult?.let { appendLog("startDaemon: ${it.message}") }
                showFeedback(startResult?.message ?: pairResult.message)
                refreshStatus()
            }
        }
    }

    private fun showHowToUseDialog() {
        val body = buildString {
            append(getString(R.string.guide_step_1_title)).append("\n")
            append(getString(R.string.guide_step_1_body)).append("\n\n")
            append(getString(R.string.guide_step_2_title)).append("\n")
            append(getString(R.string.guide_step_2_body)).append("\n\n")
            append(getString(R.string.guide_step_3_title)).append("\n")
            append(getString(R.string.guide_step_3_body))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.how_to_use_title)
            .setMessage(body)
            .setPositiveButton(R.string.btn_got_it, null)
            .show()
    }

    private fun requestPinTile(
        tileClass: Class<out TileService>,
        label: String,
        iconRes: Int,
    ) {
        val sbm = getSystemService(StatusBarManager::class.java)
        if (sbm == null) {
            showFeedback("StatusBarManager unavailable")
            return
        }
        sbm.requestAddTileService(
            ComponentName(this, tileClass),
            label,
            Icon.createWithResource(this, iconRes),
            mainExecutor,
        ) { result ->
            val msg = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "$label added to Quick Settings"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "$label is already pinned"
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tile not added"
                else -> "Request finished (code=$result)"
            }
            showFeedback(msg)
        }
    }

    private fun refreshStatus() {
        val appCtx = applicationContext
        HotspotClient.executor.execute {
            val status = HotspotClient.getStatus()
            runOnUiThread {
                val changed = daemonOnline != status.daemonOnline
                daemonOnline = status.daemonOnline
                if (status.daemonOnline) {
                    WirelessAdbManager.setPaired(appCtx, true)
                }
                status.capabilities?.let { caps ->
                    lastCapabilities = caps
                    syncTileComponentVisibility(caps)
                }
                renderServiceState(status.daemonOnline, animate = changed)
                renderCapabilities(status.daemonOnline, status.capabilities ?: lastCapabilities)
                renderHotspotStatus(status)
                appendLog(status.raw)
                HotspotTileController.applyStatusToAllTiles(appCtx, status, wakeOthers = true)
            }
        }
    }

    private fun runDaemonAction(label: String, action: () -> HotspotStatus) {
        if (!daemonOnline) {
            showFeedback("Start the service first")
            return
        }
        setHotspotControlsEnabled(enabled = false, allowStop = false)
        appendLog("-> $label")
        val appCtx = applicationContext
        HotspotClient.executor.execute {
            val status = action()
            runOnUiThread {
                daemonOnline = status.daemonOnline
                status.capabilities?.let { caps ->
                    lastCapabilities = caps
                    syncTileComponentVisibility(caps)
                }
                renderServiceState(status.daemonOnline, animate = false)
                renderCapabilities(status.daemonOnline, status.capabilities ?: lastCapabilities)
                renderHotspotStatus(status)
                appendLog(status.raw)
                HotspotTileController.applyStatusToAllTiles(appCtx, status, wakeOthers = true)
            }
        }
    }

    private fun syncTileComponentVisibility(caps: WifiCapabilities) {
        setComponentEnabled(Hotspot24TileService::class.java, enabled = true, defaultEnabled = true)
        setComponentEnabled(Hotspot5TileService::class.java, enabled = caps.supports5Ghz, defaultEnabled = true)
        setComponentEnabled(HotspotDualTileService::class.java, enabled = caps.supportsBridgedAp, defaultEnabled = false)
    }

    private fun setComponentEnabled(
        tileClass: Class<out TileService>,
        enabled: Boolean,
        defaultEnabled: Boolean,
    ) {
        val component = ComponentName(this, tileClass)
        val current = packageManager.getComponentEnabledSetting(component)
        val desired = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val effectiveCurrent = when (current) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            else -> if (defaultEnabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        }
        if (effectiveCurrent != desired) {
            packageManager.setComponentEnabledSetting(component, desired, PackageManager.DONT_KILL_APP)
        }
    }

    private fun renderCapabilities(online: Boolean, caps: WifiCapabilities?) {
        if (!online || caps == null) {
            hsvCapabilities.visibility = View.GONE
            return
        }

        val labels = buildList {
            if (!caps.supports5Ghz && !caps.supportsBridgedAp) {
                add("2.4 GHz Only")
            } else {
                if (caps.supports24Ghz) add("2.4 GHz")
                if (caps.supports5Ghz) add("5 GHz")
                if (caps.supports6Ghz) add("6 GHz")
                if (caps.supportsWifi6) add("Wi-Fi 6")
                if (caps.supportsBridgedAp) add("Dual-Band AP")
            }
        }

        rowCapabilities.removeAllViews()
        val density = resources.displayMetrics.density
        val padH = (10 * density).toInt()
        val padV = (5 * density).toInt()
        val gap = (8 * density).toInt()
        val pillBg = ContextCompat.getColor(this, R.color.pill_muted_bg)
        val pillFg = ContextCompat.getColor(this, R.color.pill_muted_fg)

        labels.forEachIndexed { index, text ->
            val chip = TextView(this).apply {
                this.text = text
                textSize = 12f
                setTextColor(pillFg)
                setBackgroundResource(R.drawable.bg_pill)
                backgroundTintList = ColorStateList.valueOf(pillBg)
                setPadding(padH, padV, padH, padV)
                paint.isFakeBoldText = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (index > 0) marginStart = gap
                }
            }
            rowCapabilities.addView(chip)
        }
        hsvCapabilities.visibility = if (labels.isNotEmpty()) View.VISIBLE else View.GONE

        // Adapt preset buttons & pin buttons to detected hardware
        val show5g = caps.supports5Ghz
        val showDual = caps.supportsBridgedAp

        btnToggle5.visibility = if (show5g) View.VISIBLE else View.GONE
        (btnToggle24.layoutParams as LinearLayout.LayoutParams).marginEnd = if (show5g) (6 * density).toInt() else 0
        tvPreset5Sub.setText(if (caps.supportsWifi6) R.string.preset_5_sub else R.string.preset_5_sub_plain)

        btnToggleDual.visibility = if (showDual) View.VISIBLE else View.GONE
        tvSingleBandNote.visibility = if (!show5g) View.VISIBLE else View.GONE

        btnAddTile5.visibility = if (show5g) View.VISIBLE else View.GONE
        (btnAddTile24.layoutParams as LinearLayout.LayoutParams).marginEnd = if (show5g) (6 * density).toInt() else 0
        btnAddTileDual.visibility = if (showDual) View.VISIBLE else View.GONE
    }

    private fun renderServiceState(online: Boolean, animate: Boolean) {
        if (animate) animateLayoutChange()

        val emerald = ContextCompat.getColor(this, R.color.signal_emerald)
        val emeraldBg = ContextCompat.getColor(this, R.color.signal_emerald_container)
        val amber = ContextCompat.getColor(this, R.color.signal_amber)
        val amberBg = ContextCompat.getColor(this, R.color.signal_amber_container)
        val paired = WirelessAdbManager.isPaired(this)
        val hasWss = WirelessAdbManager.hasWriteSecureSettings(this)

        if (online) {
            viewStatusDot.backgroundTintList = ColorStateList.valueOf(emerald)
            tvServicePill.text = getString(R.string.service_running)
            tvServicePill.setTextColor(emerald)
            pillService.backgroundTintList = ColorStateList.valueOf(emeraldBg)
            cardServiceBanner.visibility = View.GONE
            cardSetupGuide.visibility = View.GONE
            tvFooterMeta.text = getString(R.string.service_subtitle_running)
            tvFooterMeta.visibility = View.VISIBLE
            setHotspotControlsEnabled(enabled = true, allowStop = lastHotspotEnabled)
        } else {
            viewStatusDot.backgroundTintList = ColorStateList.valueOf(amber)
            tvServicePill.text = getString(R.string.service_stopped)
            tvServicePill.setTextColor(amber)
            pillService.backgroundTintList = ColorStateList.valueOf(amberBg)
            cardServiceBanner.visibility = View.VISIBLE
            tvFooterMeta.visibility = View.GONE

            val showGuide = !paired && !WirelessAdbManager.isSetupGuideDismissed(this)
            cardSetupGuide.visibility = if (showGuide) View.VISIBLE else View.GONE

            if (paired) {
                tvServiceTitle.text = getString(R.string.service_stopped)
                tvServiceSubtitle.text = getString(
                    if (hasWss) R.string.service_subtitle_paired_wss else R.string.service_subtitle_paired,
                )
                btnPrimaryService.text = getString(R.string.btn_start_service)
                btnSecondaryPair.text = getString(R.string.btn_repair)
            } else {
                tvServiceTitle.text = "Setup required"
                tvServiceSubtitle.text = getString(R.string.service_subtitle_unpaired)
                btnPrimaryService.text = getString(R.string.btn_pair_device)
                btnSecondaryPair.text = getString(R.string.btn_manual_pair)
            }
            setHotspotControlsEnabled(enabled = false, allowStop = false)
        }
    }

    private fun renderHotspotStatus(status: HotspotStatus) {
        val emerald = ContextCompat.getColor(this, R.color.signal_emerald)
        val emeraldBg = ContextCompat.getColor(this, R.color.signal_emerald_container)
        val mutedFg = ContextCompat.getColor(this, R.color.pill_muted_fg)
        val mutedBg = ContextCompat.getColor(this, R.color.pill_muted_bg)
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val secondaryText = ContextCompat.getColor(this, R.color.text_secondary)

        lastHotspotEnabled = status.daemonOnline && status.enabled

        if (!status.daemonOnline) {
            tvSsid.text = "—"
            tvBand.text = "—"
            tvWifi6Value.text = "—"
            tvWifi6Value.setTextColor(secondaryText)
            viewHotspotDot.backgroundTintList = ColorStateList.valueOf(mutedFg)
            tvHotspotPill.text = getString(R.string.label_status_offline)
            tvHotspotPill.setTextColor(mutedFg)
            pillHotspot.backgroundTintList = ColorStateList.valueOf(mutedBg)
            tvErrorBrief.visibility = View.GONE
            applyPresetStyle(btnToggle24, ivPreset24, dotPreset24, tvPreset24Title, tvPreset24Sub, active = false)
            applyPresetStyle(btnToggle5, ivPreset5, dotPreset5, tvPreset5Title, tvPreset5Sub, active = false)
            applyPresetStyle(btnToggleDual, ivPresetDual, dotPresetDual, tvPresetDualTitle, tvPresetDualSub, active = false)
            setHotspotControlsEnabled(enabled = false, allowStop = false)
            return
        }

        if (status.enabled) {
            viewHotspotDot.backgroundTintList = ColorStateList.valueOf(emerald)
            tvHotspotPill.text = getString(R.string.label_status_on)
            tvHotspotPill.setTextColor(emerald)
            pillHotspot.backgroundTintList = ColorStateList.valueOf(emeraldBg)
        } else {
            viewHotspotDot.backgroundTintList = ColorStateList.valueOf(mutedFg)
            tvHotspotPill.text = getString(R.string.label_status_off)
            tvHotspotPill.setTextColor(mutedFg)
            pillHotspot.backgroundTintList = ColorStateList.valueOf(mutedBg)
        }

        tvSsid.text = status.ssid.ifEmpty { "—" }
        tvBand.text = when {
            status.channelCount >= 2 -> "Dual (2.4 + 5)"
            status.band == 1 -> "2.4 GHz"
            status.band == 2 -> "5 GHz"
            status.band == 3 -> "2.4 + 5 GHz"
            status.band == 4 -> "6 GHz"
            else -> "—"
        }

        if (status.wifi6) {
            tvWifi6Value.text = "Wi-Fi 6 (ax)"
            tvWifi6Value.setTextColor(emerald)
        } else {
            tvWifi6Value.text = "Wi-Fi 4/5"
            tvWifi6Value.setTextColor(primaryText)
        }

        val active24 = status.matchesPreset(HotspotStatus.PRESET_24GHZ)
        val active5 = status.matchesPreset(HotspotStatus.PRESET_5GHZ_WIFI6)
        val activeDual = status.matchesPreset(HotspotStatus.PRESET_DUAL_BAND)
        applyPresetStyle(btnToggle24, ivPreset24, dotPreset24, tvPreset24Title, tvPreset24Sub, active = active24)
        applyPresetStyle(btnToggle5, ivPreset5, dotPreset5, tvPreset5Title, tvPreset5Sub, active = active5)
        applyPresetStyle(btnToggleDual, ivPresetDual, dotPresetDual, tvPresetDualTitle, tvPresetDualSub, active = activeDual)
        setHotspotControlsEnabled(enabled = true, allowStop = status.enabled)

        val firstError = status.error?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
        if (firstError != null) {
            tvErrorBrief.text = firstError
            tvErrorBrief.visibility = View.VISIBLE
        } else {
            tvErrorBrief.visibility = View.GONE
        }
    }

    private fun applyPresetStyle(
        container: LinearLayout,
        icon: ImageView,
        dot: View,
        title: TextView,
        subtitle: TextView,
        active: Boolean,
    ) {
        val emerald = ContextCompat.getColor(this, R.color.signal_emerald)
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val secondaryText = ContextCompat.getColor(this, R.color.text_secondary)

        container.setBackgroundResource(
            if (active) R.drawable.bg_preset_active else R.drawable.bg_preset_inactive,
        )
        container.isSelected = active
        ViewCompat.setStateDescription(container, if (active) "Active" else "Inactive")
        dot.visibility = if (active) View.VISIBLE else View.INVISIBLE
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(if (active) emerald else primaryText))
        title.setTextColor(if (active) emerald else primaryText)
        subtitle.setTextColor(if (active) emerald else secondaryText)
    }

    private fun setHotspotControlsEnabled(enabled: Boolean, allowStop: Boolean) {
        btnToggle24.isEnabled = enabled
        btnToggle5.isEnabled = enabled
        btnToggleDual.isEnabled = enabled
        btnStopHotspot.isEnabled = allowStop
        btnToggle24.alpha = if (enabled) 1f else 0.45f
        btnToggle5.alpha = if (enabled) 1f else 0.45f
        btnToggleDual.alpha = if (enabled) 1f else 0.45f
        btnStopHotspot.alpha = if (allowStop) 1f else 0.4f
    }

    private fun animateLayoutChange() {
        val transition = AutoTransition().apply { duration = 180L }
        TransitionManager.beginDelayedTransition(contentColumn, transition)
    }

    private fun showFeedback(message: String) {
        Snackbar.make(contentColumn, message, Snackbar.LENGTH_SHORT)
            .setBackgroundTint(ContextCompat.getColor(this, R.color.bg_surface_elevated))
            .setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            .show()
    }

    private fun appendLog(message: String) {
        val ts = timeFormat.format(Date())
        if (logBuffer.isNotEmpty()) logBuffer.append("\n\n")
        logBuffer.append("[$ts] ").append(message)
        if (logBuffer.length > 16_000) {
            logBuffer.delete(0, logBuffer.length - 12_000)
        }
        tvLog.text = logBuffer.toString()
    }
}
