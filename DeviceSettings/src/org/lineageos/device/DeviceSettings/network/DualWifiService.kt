/*
 * Copyright (C) 2026 LunarisOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.DeviceSettings.network

import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.TileService
import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.Date
import java.util.TreeSet
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.lineageos.device.DeviceSettings.DeviceKeys
import org.lineageos.device.DeviceSettings.R
import org.lineageos.device.DeviceSettings.defaultPrefs

/** Live snapshot of Dual Wi-Fi connections for the Compose UI and QS tile. */
data class DualWifiState(
    val running: Boolean = false,
    val main: String? = null,
    val mainSsid: String? = null,
    val mainDetail: String? = null,
    val mainBand: Int = 0,
    val backup: String? = null,
    val backupDetail: String? = null,
    val onBackup: Boolean = false,
    val paused: Boolean = false,
)

/** A saved Wi-Fi SSID offered as a backup choice; [unavailable] is null when usable right now. */
data class DualWifiChoice(
    val ssid: String,
    val unavailable: String? = null,
)

/**
 * Dual Wi-Fi: keeps a ready backup Wi-Fi on the other band alongside the main Wi-Fi using Android's
 * multi-internet STA+STA mode (`WIFI_MULTI_INTERNET_MODE_MULTI_AP`).
 *
 * - Band-aware BSSID pinning: a chosen backup pins its band request to the strongest BSSID on a
 *   band different from the main network (same-band choices are never pinned so
 *   `WifiConnectivityManager` does not lose all secondary candidates).
 * - Fast switch: while a backup is connected, the screen is interactive, and apps are on the main
 *   network, probes the main network every 10 s with a hard 5 s deadline (covering hung DNS); after
 *   two consecutive failures reports it via `reportNetworkConnectivity(main, false)` with 30 s
 *   back-off so `NetworkMonitor` revalidates immediately instead of waiting ~2 min.
 * - Save battery when locked: tracks `PowerManager.isInteractive` via `DisplayManager.DisplayListener`
 *   (binder callback, avoiding deferred `ACTION_SCREEN_ON/OFF` broadcasts while backgrounded) and
 *   releases/restores band requests cleanly.
 */
class DualWifiService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val callbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private val bandCallbacks = mutableListOf<ConnectivityManager.NetworkCallback>()
    private val wifiNets = HashMap<Network, WifiInfo>()

    private var defaultNet: Network? = null
    private var seenPrimary: Network? = null
    private var pin: ScanResult? = null
    private var pinnedBssid: String? = null
    private var requested = false
    private var paused = false
    private var quiet = false
    private var feedbackUntil = 0L

    private var mainLabel: String? = null
    private var backupLabel: String? = null
    private var onBackup = false
    private var shownBackup: String? = null
    private var shownOnBackup = false
    private var baseline = false

    private val announceRunnable = Runnable { announce() }
    private var displayListener: DisplayManager.DisplayListener? = null

    private val probeLock = Any()
    private var probeThread: HandlerThread? = null
    private var probeHandler: Handler? = null
    private var probeExecutor: ExecutorService? = null
    private var probeActive = false
    @Volatile
    private var probeTarget: Network? = null
    @Volatile
    private var interactive = true
    private var probeFails = 0
    @Volatile
    private var inFlightProbe: Future<Boolean>? = null
    @Volatile
    private var destroyed = false
    private val probeRunnable = Runnable { probeTick() }

    override fun onCreate() {
        super.onCreate()
        if (!isEnabled(this)) {
            stopSelf()
            return
        }
        val wifi = getSystemService(WifiManager::class.java)
        if (wifi != null && isSupported(this)) {
            runCatching {
                wifi.setStaConcurrencyForMultiInternetMode(
                    WifiManager.WIFI_MULTI_INTERNET_MODE_MULTI_AP,
                )
            }.onFailure { Log.w(TAG, "Failed to re-apply multi-internet mode on create", it) }
        }
        runCatching {
            getSystemService(NotificationManager::class.java)?.deleteNotificationChannel(OLD_CHANNEL)
        }

        syncDisplayListener()
        syncRequests()

        val cm = getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            val wifiCb = object : ConnectivityManager.NetworkCallback(
                ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
            ) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val info = caps.transportInfo as? WifiInfo ?: return
                    wifiNets[network] = info
                    update()
                }

                override fun onLost(network: Network) {
                    wifiNets.remove(network)
                    update()
                }
            }
            runCatching {
                cm.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                        .build(),
                    wifiCb,
                    handler,
                )
                callbacks.add(wifiCb)
            }.onFailure { Log.w(TAG, "Failed to register Wi-Fi tracker callback", it) }

            val defCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    defaultNet = network
                    update()
                }

                override fun onLost(network: Network) {
                    if (network == defaultNet) {
                        defaultNet = null
                        update()
                    }
                }
            }
            runCatching {
                cm.registerDefaultNetworkCallback(defCb, handler)
                callbacks.add(defCb)
            }.onFailure { Log.w(TAG, "Failed to register default network callback", it) }
        }

        syncProbeThread()
        update()
    }

    private fun syncDisplayListener() {
        val pm = getSystemService(PowerManager::class.java)
        val saveLocked = defaultPrefs().getBoolean(DeviceKeys.DUAL_WIFI_SAVE_LOCKED, false)
        val fastSwitch = defaultPrefs().getBoolean(DeviceKeys.DUAL_WIFI_FAST, true)
        val want = saveLocked || fastSwitch
        interactive = pm?.isInteractive == true
        if (want) {
            paused = saveLocked && !interactive
            if (displayListener == null) {
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayChanged(displayId: Int) {
                        val nowInteractive = pm?.isInteractive == true
                        val saveLockedNow =
                            defaultPrefs().getBoolean(DeviceKeys.DUAL_WIFI_SAVE_LOCKED, false)
                        val nowPaused = saveLockedNow && !nowInteractive
                        if (nowInteractive == interactive && nowPaused == paused) return
                        val pausedChanged = nowPaused != paused
                        interactive = nowInteractive
                        paused = nowPaused
                        if (pausedChanged) {
                            if (paused && backupLabel != null) quiet = true
                            syncRequests()
                            update()
                        } else {
                            syncProbeSchedule()
                        }
                    }
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                }
                displayListener = listener
                getSystemService(DisplayManager::class.java)
                    ?.registerDisplayListener(listener, handler)
            }
        } else {
            displayListener?.let {
                getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(it)
            }
            displayListener = null
            paused = false
        }
    }

    private fun syncProbeThread() {
        val want = defaultPrefs().getBoolean(DeviceKeys.DUAL_WIFI_FAST, true)
        if (want && probeThread == null) {
            val thread = HandlerThread(TAG).apply { start() }
            val executor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "$TAG-probe").apply { isDaemon = true }
            }
            synchronized(probeLock) {
                probeThread = thread
                probeHandler = Handler(thread.looper)
                probeExecutor = executor
                probeActive = false
                probeFails = 0
            }
            syncProbeSchedule()
        } else if (!want && probeThread != null) {
            stopProbeResources()
        }
    }

    private fun stopProbeResources() {
        val thread: HandlerThread?
        val executor: ExecutorService?
        synchronized(probeLock) {
            probeActive = false
            probeFails = 0
            probeHandler?.removeCallbacks(probeRunnable)
            probeHandler = null
            thread = probeThread
            probeThread = null
            executor = probeExecutor
            probeExecutor = null
        }
        inFlightProbe?.cancel(true)
        inFlightProbe = null
        thread?.quitSafely()
        executor?.shutdownNow()
    }

    private fun syncProbeSchedule() {
        val nowInteractive = getSystemService(PowerManager::class.java)?.isInteractive == true
        interactive = nowInteractive
        synchronized(probeLock) {
            val h = probeHandler
            val shouldRun = !destroyed && h != null && probeTarget != null && nowInteractive
            if (shouldRun) {
                if (!probeActive) {
                    probeActive = true
                    h!!.postDelayed(probeRunnable, PROBE_INTERVAL_MS)
                }
            } else {
                probeActive = false
                probeFails = 0
                h?.removeCallbacks(probeRunnable)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.getBooleanExtra(EXTRA_USER, false) == true) {
            feedbackUntil = SystemClock.elapsedRealtime() + FEEDBACK_MS
        }
        syncDisplayListener()
        syncProbeThread()
        seenPrimary = null
        syncRequests()
        update()
        return START_STICKY
    }

    private fun feedback(): Boolean = SystemClock.elapsedRealtime() < feedbackUntil

    private fun onNewPrimary(primary: WifiInfo) {
        val chosen = defaultPrefs().getString(DeviceKeys.DUAL_WIFI_BACKUP, "").orEmpty()
        if (chosen.isEmpty()) {
            pin = null
        } else {
            val scan = getSystemService(WifiManager::class.java)?.scanResults.orEmpty()
            pin = strongest(scan, chosen, bandOf(primary.frequency))
            if (pin == null) {
                Log.w(TAG, "$chosen not usable as backup next to ${primary.ssid}")
                if (feedback()) {
                    toast(getString(R.string.dual_wifi_toast_unavailable, chosen))
                }
            }
        }
        syncRequests()
    }

    private fun syncRequests() {
        val bssid = pin?.BSSID
        val want = !paused
        if (want == requested && (!want || bssid == pinnedBssid)) return

        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        for (cb in bandCallbacks) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        bandCallbacks.clear()
        requested = want
        pinnedBssid = if (want) bssid else null
        if (!want) {
            Log.i(TAG, "backup paused")
            return
        }
        for (band in BANDS) {
            val spec = WifiNetworkSpecifier.Builder().setBand(band)
            val currentPin = pin
            if (currentPin != null && bandOf(currentPin.frequency) == band) {
                runCatching { spec.setBssid(MacAddress.fromString(currentPin.BSSID)) }
                Log.i(TAG, "band $band pinned to ${currentPin.getWifiSsid()?.toString().orEmpty()}")
            }
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec.build())
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.i(TAG, "band $band connected: $network")
                }

                override fun onLost(network: Network) {
                    Log.i(TAG, "band $band lost: $network")
                }
            }
            try {
                cm.requestNetwork(request, cb)
                bandCallbacks.add(cb)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to request network for band $band", t)
            }
        }
    }

    private fun update() {
        var primary: Network? = null
        var secondary: Network? = null
        var primaryInfo: WifiInfo? = null
        var secondaryInfo: WifiInfo? = null

        for ((net, info) in wifiNets) {
            if (info.isPrimary) {
                primary = net
                primaryInfo = info
            } else {
                secondary = net
                secondaryInfo = info
            }
        }
        if (primary != null && primary != seenPrimary && primaryInfo != null) {
            seenPrimary = primary
            onNewPrimary(primaryInfo)
        }
        mainLabel = primaryInfo?.let { formatLabel(it) }
        backupLabel = secondaryInfo?.let { formatLabel(it) }
        onBackup = secondary != null && secondary == defaultNet
        probeTarget = if (secondary != null && !onBackup) primary else null
        syncProbeSchedule()

        publishState(
            this,
            DualWifiState(
                running = true,
                main = mainLabel,
                mainSsid = primaryInfo?.let { unquote(it.ssid) },
                mainDetail = primaryInfo?.let { formatDetail(it) },
                mainBand = primaryInfo?.let { bandOf(it.frequency) } ?: 0,
                backup = backupLabel,
                backupDetail = secondaryInfo?.let { formatDetail(it) },
                onBackup = onBackup,
                paused = paused,
            ),
        )
        handler.removeCallbacks(announceRunnable)
        handler.postDelayed(announceRunnable, ANNOUNCE_DELAY_MS)
    }

    private fun announce() {
        if (baseline) {
            if (backupLabel != shownBackup) {
                val curBackup = backupLabel
                if (curBackup != null) {
                    if (feedback()) {
                        toast(getString(R.string.dual_wifi_toast_ready, curBackup))
                        feedbackUntil = 0L
                    }
                    if (!quiet) {
                        addLog(getString(R.string.dual_wifi_log_backup_on, curBackup))
                    }
                    quiet = false
                } else if (!quiet && shownBackup != null) {
                    addLog(getString(R.string.dual_wifi_log_backup_off, shownBackup))
                }
            }
            if (onBackup && !shownOnBackup && backupLabel != null) {
                val msg = getString(R.string.dual_wifi_toast_switched, backupLabel)
                addLog(msg)
                toast(msg)
            } else if (!onBackup && shownOnBackup && mainLabel != null) {
                val msg = getString(R.string.dual_wifi_toast_back, mainLabel)
                addLog(msg)
                toast(msg)
            }
        }
        baseline = true
        shownBackup = backupLabel
        shownOnBackup = onBackup
    }

    private fun toast(msg: String) {
        Log.i(TAG, "toast: $msg")
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun addLog(msg: String) {
        Log.i(TAG, "log: $msg")
        val entry = "${DateFormat.getTimeFormat(this).format(Date())}  $msg"
        val updated = buildList {
            add(entry)
            addAll(_activityLog.value.take(LOG_SIZE - 1))
        }
        _activityLog.value = updated
        requestTileUpdate(this)
    }

    private fun probeTick() {
        val target: Network
        val nowInteractive = getSystemService(PowerManager::class.java)?.isInteractive == true
        interactive = nowInteractive
        synchronized(probeLock) {
            if (destroyed || !probeActive) {
                probeFails = 0
                return
            }
            val currentTarget = probeTarget
            if (currentTarget == null || !nowInteractive) {
                probeActive = false
                probeFails = 0
                return
            }
            target = currentTarget
        }

        var nextDelay = PROBE_INTERVAL_MS
        if (probeWithDeadline(target)) {
            synchronized(probeLock) { probeFails = 0 }
        } else {
            val reportFailure = synchronized(probeLock) {
                if (destroyed || !probeActive || probeTarget != target || !interactive) {
                    probeFails = 0
                    false
                } else if (++probeFails >= PROBE_FAILS) {
                    probeFails = 0
                    nextDelay = PROBE_BACKOFF_MS
                    true
                } else {
                    false
                }
            }
            if (reportFailure) {
                handler.post {
                    if (destroyed) return@post
                    Log.i(TAG, "main network not responding, asking for revalidation")
                    addLog(getString(R.string.dual_wifi_log_fast))
                    getSystemService(ConnectivityManager::class.java)
                        ?.reportNetworkConnectivity(target, false)
                }
            }
        }

        val stillInteractive = getSystemService(PowerManager::class.java)?.isInteractive == true
        interactive = stillInteractive
        synchronized(probeLock) {
            val h = probeHandler
            if (!destroyed && probeActive && h != null && probeTarget != null && stillInteractive) {
                h.removeCallbacks(probeRunnable)
                h.postDelayed(probeRunnable, nextDelay)
            } else {
                probeActive = false
                probeFails = 0
            }
        }
    }

    private fun probeWithDeadline(network: Network): Boolean {
        val existing = inFlightProbe
        if (existing != null && !existing.isDone) return false
        val executor = synchronized(probeLock) { probeExecutor } ?: return false
        val future = try {
            executor.submit(Callable { probe(network) })
        } catch (_: RejectedExecutionException) {
            return false
        }
        inFlightProbe = future
        return try {
            future.get(PROBE_DEADLINE_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun probe(network: Network): Boolean {
        val configured = Settings.Global.getString(contentResolver, "captive_portal_https_url")?.trim()
        val targetUrl = if (
            !configured.isNullOrEmpty() &&
            (configured.startsWith("https://", ignoreCase = true) ||
                configured.startsWith("http://", ignoreCase = true))
        ) {
            configured
        } else {
            PROBE_URL
        }
        var conn: HttpURLConnection? = null
        return try {
            val opened = network.openConnection(URL(targetUrl)) as? HttpURLConnection ?: return false
            conn = opened.apply {
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                useCaches = false
                instanceFollowRedirects = false
            }
            conn.responseCode == 204
        } catch (e: Exception) {
            Log.d(TAG, "probe failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    override fun onDestroy() {
        destroyed = true
        val cm = getSystemService(ConnectivityManager::class.java)
        for (cb in callbacks) runCatching { cm?.unregisterNetworkCallback(cb) }
        callbacks.clear()
        for (cb in bandCallbacks) runCatching { cm?.unregisterNetworkCallback(cb) }
        bandCallbacks.clear()
        displayListener?.let {
            getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(it)
        }
        displayListener = null
        stopProbeResources()
        handler.removeCallbacks(announceRunnable)
        wifiNets.clear()
        publishState(this, DualWifiState())
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "DualWifiService"
        private const val EXTRA_USER = "user"
        private const val OLD_CHANNEL = "dual_wifi"
        private val BANDS = intArrayOf(ScanResult.WIFI_BAND_24_GHZ, ScanResult.WIFI_BAND_5_GHZ)

        private const val ANNOUNCE_DELAY_MS = 1500L
        private const val FEEDBACK_MS = 60_000L
        private const val PROBE_INTERVAL_MS = 10_000L
        private const val PROBE_BACKOFF_MS = 30_000L
        private const val PROBE_TIMEOUT_MS = 3000
        private const val PROBE_DEADLINE_MS = 5000L
        private const val PROBE_FAILS = 2
        private const val PROBE_URL = "https://www.google.com/generate_204"
        private const val LOG_SIZE = 8

        private val _state = MutableStateFlow(DualWifiState())
        val state: StateFlow<DualWifiState> = _state.asStateFlow()

        private val _activityLog = MutableStateFlow<List<String>>(emptyList())
        val activityLog: StateFlow<List<String>> = _activityLog.asStateFlow()

        private fun publishState(context: Context, newState: DualWifiState) {
            _state.value = newState
            requestTileUpdate(context)
        }

        private fun requestTileUpdate(context: Context) {
            runCatching {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, DualWifiTileService::class.java),
                )
            }
        }

        @JvmStatic
        fun isSupported(context: Context): Boolean {
            val wifi = context.getSystemService(WifiManager::class.java) ?: return false
            return runCatching { wifi.isStaConcurrencyForMultiInternetSupported }.getOrDefault(false)
        }

        @JvmStatic
        fun isEnabled(context: Context): Boolean =
            context.defaultPrefs().getBoolean(DeviceKeys.DUAL_WIFI, false)

        @JvmStatic
        fun apply(context: Context): Boolean = apply(context, user = false)

        @JvmStatic
        fun apply(context: Context, user: Boolean): Boolean {
            if (!isSupported(context)) return false
            val enabled = isEnabled(context)
            val wifi = context.getSystemService(WifiManager::class.java) ?: return false
            val mode = if (enabled) {
                WifiManager.WIFI_MULTI_INTERNET_MODE_MULTI_AP
            } else {
                WifiManager.WIFI_MULTI_INTERNET_MODE_DISABLED
            }
            val accepted = runCatching { wifi.setStaConcurrencyForMultiInternetMode(mode) }
                .onFailure { Log.w(TAG, "Failed to set multi-internet mode $mode", it) }
                .getOrDefault(false)
            val service = Intent(context, DualWifiService::class.java)
            if (enabled && accepted) {
                runCatching { context.startService(service.putExtra(EXTRA_USER, user)) }
                    .onFailure { Log.w(TAG, "Failed to start DualWifiService", it) }
            } else {
                runCatching { context.stopService(service) }
                publishState(context, DualWifiState())
            }
            Log.i(TAG, "mode=$mode accepted=$accepted")
            return if (enabled) accepted else true
        }

        private fun activeMainWifiInfo(context: Context): WifiInfo? {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val fromCm = runCatching {
                cm?.activeNetwork?.let { cm.getNetworkCapabilities(it)?.transportInfo as? WifiInfo }
            }.getOrNull()
            if (fromCm != null && fromCm.frequency > 0) return fromCm
            val wm = context.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            return runCatching { wm?.connectionInfo }
                .getOrNull()
                ?.takeIf { it.networkId != -1 && it.frequency > 0 }
        }

        /** Live state if service is running, otherwise current primary Wi-Fi snapshot for UI display. */
        fun snapshotState(context: Context): DualWifiState {
            val cur = _state.value
            if (cur.running) return cur
            val info = activeMainWifiInfo(context) ?: return cur
            return DualWifiState(
                running = false,
                main = formatLabel(info),
                mainSsid = unquote(info.ssid),
                mainDetail = formatDetail(info),
                mainBand = bandOf(info.frequency),
            )
        }

        /** Saved Wi-Fi networks with eligibility status relative to the current main network. */
        fun choices(context: Context): List<DualWifiChoice> {
            val wm = context.getSystemService(WifiManager::class.java) ?: return emptyList()
            val scan = runCatching { wm.scanResults }.getOrDefault(emptyList())
            val cur = snapshotState(context)
            val ssids = TreeSet<String>()
            @Suppress("DEPRECATION")
            val saved = runCatching { wm.configuredNetworks }.getOrNull().orEmpty()
            for (cfg in saved) {
                val raw = cfg.SSID ?: continue
                val clean = unquote(raw)
                if (clean.isNotBlank()) ssids.add(clean)
            }
            return ssids.map { ssid ->
                val why = if (strongest(scan, ssid, cur.mainBand) == null) {
                    when {
                        ssid == cur.mainSsid -> context.getString(R.string.dual_wifi_choice_main)
                        strongest(scan, ssid, 0) != null ->
                            context.getString(R.string.dual_wifi_choice_same_band)
                        else -> context.getString(R.string.dual_wifi_choice_out_of_range)
                    }
                } else {
                    null
                }
                DualWifiChoice(ssid = ssid, unavailable = why)
            }
        }

        private fun unquote(ssid: String?): String {
            if (ssid == null) return ""
            return if (ssid.length > 1 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                ssid.substring(1, ssid.length - 1)
            } else {
                ssid
            }
        }

        private fun bandOf(mhz: Int): Int = when {
            mhz <= 0 -> 0
            mhz < 3000 -> ScanResult.WIFI_BAND_24_GHZ
            mhz < 5925 -> ScanResult.WIFI_BAND_5_GHZ
            else -> ScanResult.WIFI_BAND_6_GHZ
        }

        private fun strongest(scan: List<ScanResult>, ssid: String, excludeBand: Int): ScanResult? {
            var best: ScanResult? = null
            for (r in scan) {
                val b = bandOf(r.frequency)
                @Suppress("DEPRECATION")
                val rSsid = r.SSID
                if (ssid == rSsid && b != excludeBand && (b == BANDS[0] || b == BANDS[1]) &&
                    (best == null || r.level > best.level)
                ) {
                    best = r
                }
            }
            return best
        }

        private fun formatLabel(info: WifiInfo): String {
            val mhz = info.frequency
            val band = when {
                mhz < 3000 -> "2.4 GHz"
                mhz < 5925 -> "5 GHz"
                else -> "6 GHz"
            }
            return "${unquote(info.ssid)} ($band)"
        }

        private fun formatDetail(info: WifiInfo): String =
            "${info.rssi} dBm · ${info.linkSpeed} Mbps"
    }
}
