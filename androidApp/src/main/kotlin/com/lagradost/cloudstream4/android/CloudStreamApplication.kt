package com.lagradost.cloudstream4.android

import android.app.Application
import coil3.request.allowRgb565
import com.lagradost.cloudstream4.desktop.AndroidHost
import kotlinx.coroutines.launch
import com.lagradost.cloudstream4.desktop.player.ExoVideoEngine
import com.lagradost.cloudstream4.desktop.plugins.ExtensionManager

class CloudStreamApplication : Application() {
    /** One player for the whole app, like the Mac app's single player. */
    val engine: ExoVideoEngine by lazy { ExoVideoEngine(this) }

    /** Headset buttons and the lock screen's controls. */
    val controls by lazy { PlaybackControls(this) }

    private var started = false

    /** The TV gets its video through this phone: its screen may go off, the processor and Wi-Fi not. */
    @Suppress("DEPRECATION", "WakelockTimeout")
    private fun stayAwakeWhileCasting() {
        val awake = getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "HyperStream:cast").apply { setReferenceCounted(false) }
        val wifi = getSystemService(android.net.wifi.WifiManager::class.java)?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HyperStream:cast")?.apply { setReferenceCounted(false) }
        kotlinx.coroutines.MainScope().launch {
            com.lagradost.cloudstream4.desktop.cast.CastEngine.active.collect { casting ->
                if (casting) { awake.acquire(); wifi?.acquire() } else { if (awake.isHeld) awake.release(); if (wifi?.isHeld == true) wifi.release() }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        AndroidHost.init(this)
        com.lagradost.cloudstream4.desktop.player.MediaControls.host = controls
        com.lagradost.cloudstream4.desktop.shows.ShowTracker.notifier = EpisodeAlerts(this)
        EpisodeAlerts.schedule(this)
        watchNetwork()
        stayAwakeWhileCasting()
        // Pictures: a smaller memory cache than Coil's default, which sizes itself from the large
        // heap (a quarter of 224 MB on the TV). On TVs and low-memory devices pictures also use
        // 16-bit colour, half the memory, where the image has no transparency
        val tight = com.lagradost.cloudstream4.desktop.Platform.isTv ||
            getSystemService(android.app.ActivityManager::class.java).isLowRamDevice
        coil3.SingletonImageLoader.setSafe { context ->
            coil3.ImageLoader.Builder(context)
                .memoryCache { coil3.memory.MemoryCache.Builder().maxSizePercent(context, if (tight) 0.12 else 0.2).build() }
                .apply { if (tight) allowRgb565(true) }
                .build()
        }
        // The library's web view helpers (WebViewResolver, used by CloudflareKiller and many extensions) need a context
        com.lagradost.api.setContext(this)
        // Continue watching on the TV home screen
        com.lagradost.cloudstream4.desktop.WatchNext.start()
        // Read settings and history, and set up the JSON parser, while the first screen is being
        // created; the screen needs them soon after, and doing it on the UI thread held it up
        Thread {
            runCatching {
                com.lagradost.cloudstream4.desktop.data.SettingsStore.state
                com.lagradost.cloudstream4.desktop.data.LibraryStore.state
            }
        }.apply { name = "warm-up"; priority = Thread.NORM_PRIORITY }.start()
    }

    /** Tells the downloads when the connection is mobile data. */
    private fun watchNetwork() {
        val manager = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                    val metered = !capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    com.lagradost.cloudstream4.desktop.download.DownloadManager.networkChanged(metered)
                }
            })
        }
    }

    /**
     * Loads extensions once the activity exists: many cast the context they get to
     * AppCompatActivity, as upstream's app passes its main activity.
     */
    fun startExtensions() {
        if (started) return
        started = true
        ExtensionManager.start()
        // Optional sync across devices; does nothing until signed in under Settings
        com.lagradost.cloudstream4.desktop.sync.SyncManager.start()
        com.lagradost.cloudstream4.desktop.trackers.Trackers.start()
    }
}
