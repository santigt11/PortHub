package dev.porthub.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import dev.porthub.diagnostics.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** The rules downloads and builds follow: how many at once, over which network, and with how much battery. */
class Downloads(context: Context) {
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    /** Downloads from a store. */
    val downloads = Turns(prefs.getInt("at_once", 1))
    /** Copying, building and installing. One at a time: a build alone can take most of the memory. */
    val builds = Turns(1)
    val space = Space()

    var atOnce: Int
        get() = downloads.limit
        set(value) { downloads.limit = value; prefs.edit().putInt("at_once", downloads.limit).apply() }

    private var online = false
    private var metered = false
    private var percent: Int? = null
    private var charging = false
    private var once = false

    private val _hold = MutableStateFlow<Hold?>(null)
    /** What downloads wait for now; null when they may run. */
    val hold: StateFlow<Hold?> = _hold

    /** Wait for Wi-Fi or a cable instead of using mobile data. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) { prefs.edit().putBoolean("wifi_only", value).apply(); look() }

    private val manager = context.getSystemService(ConnectivityManager::class.java)

    init {
        network(runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull())
        runCatching {
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = network(capabilities)
                override fun onLost(network: Network) = network(null)
            })
        }.onFailure {
            // Android allows an app only so many of these. Without it, downloads run as if any network will do.
            Log.w("Downloads", "can't follow the network", it)
            online = true; metered = false; look()
        }
        val battery = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent) = battery(intent)
        }
        context.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::battery)
    }

    private fun network(c: NetworkCapabilities?) {
        online = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        metered = c != null && !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        // "This time" is about the connection the player is on now.
        if (online && !metered) once = false
        look()
    }

    private fun battery(intent: Intent) {
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        percent = if (scale > 0 && level >= 0 && intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) level * 100 / scale else null
        charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        look()
    }

    @Synchronized private fun look() {
        val now = Hold.of(online, metered, wifiOnly && !once, percent, charging, _hold.value)
        if (now != _hold.value) Log.i("Downloads", now?.let { "held: $it" } ?: "may run")
        _hold.value = now
    }

    /** Use mobile data until there's Wi-Fi again, without changing the setting. */
    fun mobileThisTime() { once = true; look() }

    private val locks = ConcurrentHashMap<String, Mutex>()

    /** One setup at a time for each game: they share its downloaded files. */
    suspend fun <T> alone(game: String, onWait: () -> Unit, work: suspend () -> T): T {
        val lock = locks.getOrPut(game) { Mutex() }
        if (lock.isLocked) onWait()
        return lock.withLock { work() }
    }
}
