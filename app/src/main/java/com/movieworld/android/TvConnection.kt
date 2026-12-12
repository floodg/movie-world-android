package com.movieworld.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class TvConnectionState(
    val wifi: Boolean = false,
    val searching: Boolean = false,
    val savedName: String? = null,
    val savedId: String? = null,
    val savedDescription: String? = null,
    val renderer: Renderer? = null,
    val networkKey: WifiTvNetwork = WifiTvNetwork(),
    val permissionRequired: Boolean = false,
    val locationRequired: Boolean = false,
) {
    val message get() = when {
        !wifi && savedName == null -> "Waiting for Wi-Fi"
        !wifi -> "Saved · $savedName · waiting for Wi-Fi"
        renderer != null -> "Connected · ${renderer.name}"
        searching -> "Reconnecting · ${savedName ?: "saved TV"}"
        savedName != null -> "Saved · $savedName · TV unavailable"
        networkKey.name != null -> "No TV saved for this Wi-Fi"
        else -> "Choose a TV for this connection"
    }
}

/** Selects the current SSID's last TV on startup, network changes and foreground return. */
class TvConnection private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("tv", Context.MODE_PRIVATE)
    private val profilePrefs = app.getSharedPreferences("wifi-tvs", Context.MODE_PRIVATE)
    private val profiles = WifiTvProfiles({ profilePrefs.getString(it, null) }, { key, value ->
        profilePrefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    })
    private val selection = WifiTvSelection(profiles)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val location = app.getSystemService(LocationManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(TvConnectionState())
    val state = mutableState.asStateFlow()
    private var checkedAt = 0L
    private var reconnectJob: Job? = null
    private data class WifiSnapshot(val network: Network?, val name: String?, val permission: Boolean, val location: Boolean) {
        val key get() = WifiTvNetwork(network?.networkHandle, name)
    }
    private var observed: WifiSnapshot? = null

    init {
        val id = prefs.getString("renderer-id", null)
        val description = prefs.getString("description", null)
        profiles.importLegacy(if (!id.isNullOrBlank() && !description.isNullOrBlank())
            SavedTv(id, description, prefs.getString("name", "TV") ?: "TV") else null)
        connectivity.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = recheckNetwork()
            override fun onLost(network: Network) = recheckNetwork()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = recheckNetwork()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = recheckNetwork(force = true)
        })
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = recheckNetwork()
        }, IntentFilter(LocationManager.MODE_CHANGED_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        recheckNetwork()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun snapshot(): WifiSnapshot {
        val network = currentWifiNetwork(connectivity)
        val permission = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val enabled = LocationManagerCompat.isLocationEnabled(location)
        // connectionInfo supports Android 8+; SSID is redacted without foreground location permission.
        val name = if (network != null && permission && enabled) {
            try { wifiName(wifi.connectionInfo?.ssid) } catch (_: SecurityException) { null }
        } else null
        return WifiSnapshot(network, name, permission, enabled)
    }

    private fun publish(renderer: Renderer? = null, searching: Boolean = false) {
        val now = observed ?: return
        val saved = selection.selected()
        // Compatibility keys always describe this network, never the last network visited.
        prefs.edit().apply {
            if (saved == null) { remove("description"); remove("name"); remove("renderer-id") }
            else { putString("description", saved.description); putString("name", saved.name); putString("renderer-id", saved.id) }
        }.apply()
        mutableState.value = TvConnectionState(wifi = now.network != null, searching = searching,
            savedName = saved?.name, savedId = saved?.id, savedDescription = saved?.description,
            renderer = renderer, networkKey = now.key, permissionRequired = !now.permission,
            locationRequired = now.permission && !now.location)
    }

    @Synchronized fun recheckNetwork(force: Boolean = false) {
        val next = snapshot()
        if (!force && next == observed) return
        observed = next
        selection.switch(next.key)
        selection.invalidate()
        restart()
    }

    private fun restart() {
        checkedAt = 0
        reconnectJob?.cancel()
        publish()
        reconnectJob = scope.launch {
            var failures = 0
            while (isActive) {
                val tv = refresh(force = true)
                failures = if (tv != null) 0 else failures + 1
                delay(if (tv != null) 30_000L else when (failures) {
                    1 -> 2_000L
                    2 -> 5_000L
                    3 -> 15_000L
                    else -> 30_000L
                })
            }
        }
    }

    suspend fun refresh(force: Boolean = false): Renderer? = withContext(Dispatchers.IO) { mutex.withLock {
        recheckNetwork()
        val attempt: WifiTvAttempt
        val network: Network
        synchronized(this@TvConnection) {
            if (!force && SystemClock.elapsedRealtime() - checkedAt < 15_000) return@withLock state.value.renderer
            attempt = selection.attempt() ?: run { publish(); return@withLock null }
            network = observed?.network ?: return@withLock null
            publish(state.value.renderer, searching = state.value.renderer == null)
        }
        val tv = try {
            val net = TvNetwork(app, network)
            reconnectSavedTv(attempt.saved, { net.renderer(it, timeout = 1000) }, { net.discover(it) })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        recheckNetwork()
        currentCoroutineContext().ensureActive()
        synchronized(this@TvConnection) {
            if (!selection.complete(attempt, tv?.let { SavedTv(it.id, it.description, it.name) })) return@synchronized null
            checkedAt = SystemClock.elapsedRealtime()
            publish(tv)
            tv
        }
    } }

    @Synchronized fun select(tv: Renderer, expectedNetwork: WifiTvNetwork) {
        recheckNetwork()
        check(expectedNetwork.token != null && expectedNetwork == selection.network) {
            "Wi-Fi changed. Find TVs again on the current network."
        }
        selection.choose(SavedTv(tv.id, tv.description, tv.name))
        restart()
    }

    companion object {
        @Volatile private var instance: TvConnection? = null
        fun get(context: Context): TvConnection = instance ?: synchronized(this) {
            instance ?: TvConnection(context).also { instance = it }
        }
    }
}
