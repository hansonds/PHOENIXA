package org.phoenicx.nova

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import org.phoenicx.nova.data.JellyfinApi
import org.phoenicx.nova.data.Prefs

class NovaApp : Application(), ImageLoaderFactory {

    lateinit var prefs: Prefs
        private set
    lateinit var api: JellyfinApi
        private set

    /** A touch device with a big screen (7 inches and up): rotates freely */
    val isTablet: Boolean get() = !isTv && resources.configuration.smallestScreenWidthDp >= 600

    /** TV (remote control) or phone/tablet (touch). Fire TV doesn't always report "leanback", but has no touchscreen. */
    val isTv: Boolean by lazy {
        val pm = packageManager
        val ui = getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager
        pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
            pm.hasSystemFeature("amazon.hardware.fire_tv") ||
            ui.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            !pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        installCrashLog()
        prefs = Prefs(this)
        org.phoenicx.nova.i18n.I18n.refresh()
        androidx.core.content.ContextCompat.registerReceiver(this, object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                i.getStringExtra("l")?.let { org.phoenicx.nova.i18n.I18n.choose(if (it == "auto") "" else it) }
                i.getStringExtra("r")?.let { k -> org.phoenicx.nova.season.Season.choose(if (k == "auto") null else org.phoenicx.nova.season.Region.of(k)) }
                i.getStringExtra("net")?.let { prefs.testNet = it; org.phoenicx.nova.season.Season.lookAgain() }
                i.getStringExtra("ptok")?.let { t -> val p = prefs.profiles.first(); prefs.testProfile(p.server, i.getStringExtra("pid")!!, i.getStringExtra("pname")!!, t) }
                i.getStringExtra("f")?.let { n -> val f = org.phoenicx.nova.season.Fest.entries.first { it.name == n }
                    org.phoenicx.nova.season.Season.trial.value = org.phoenicx.nova.season.Season.Trial(f, android.os.SystemClock.elapsedRealtime() + 600000) }
            }
        }, android.content.IntentFilter("px.fest"), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        api = JellyfinApi(prefs)
        if (isTv) org.phoenicx.nova.remote.TvRemote.start(this)
        // Warm up the decoder scan in the background so playback starts faster later
        Thread { runCatching { org.phoenicx.nova.player.DeviceProfile.get() } }.start()
        // Phones: "New on PHOENIXA" notifications come as pushes from the server
        runCatching { org.phoenicx.nova.notify.NewTitles.stopOldChecks(this) }
        runCatching { org.phoenicx.nova.notify.Push.initFromCache(this) }
        org.phoenicx.nova.notify.Push.syncLater(this)
        // Positions that couldn't be sent last time (app closed, no internet)
        runCatching { org.phoenicx.nova.data.WatchPosition.sync() }
        // Phones: carry on with downloads that were waiting
        if (!isTv) runCatching { org.phoenicx.nova.download.Downloads.resumePending() }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(api.http)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .diskCache {
            val dir = cacheDir.resolve("images")
            org.phoenicx.nova.data.DailyCleanup.pictures(this, dir)
            DiskCache.Builder().directory(dir).maxSizeBytes(250L * 1024 * 1024).build()
        }
        .crossfade(250)
        .respectCacheHeaders(false)
        .build()

    /** Saves the reason for a crash so it can be read in Settings (helps fixing it). */
    private fun installCrashLog() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                val when_ = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
                val mem = Runtime.getRuntime().maxMemory() / (1024 * 1024)
                crashFile().writeText("$when_ · thread ${t.name} · heap ${mem} MB\n" + sw.toString().take(6000))
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun crashFile() = filesDir.resolve("last_crash.txt")

    companion object {
        lateinit var instance: NovaApp
            private set
    }
}

/** Phones: hide the status and navigation bars for a full-screen cinema look (swipe from the edge to show them). */
fun android.app.Activity.immersiveOnPhone(
    gestureBar: Boolean = true,
    /** The player: swipes for Back and Home work at once, also while the bar is hidden */
    swipesAlways: Boolean = false,
) {
    if (NovaApp.instance.isTv) return
    val ctl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
    ctl.systemBarsBehavior =
        if (swipesAlways && usesGestures()) androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        else androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    val nav = androidx.core.view.WindowInsetsCompat.Type.navigationBars()
    ctl.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
    // Phones used with swipes: the thin line at the bottom stays, so one swipe up leaves the app
    // (while it's hidden, the first swipe only brings it back). Phones with buttons stay full screen.
    if (gestureBar && usesGestures()) {
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        ctl.isAppearanceLightNavigationBars = false
        ctl.show(nav)
    } else ctl.hide(nav)
}

/** The phone is moved through with swipes instead of the three buttons */
fun android.content.Context.usesGestures(): Boolean =
    android.os.Build.VERSION.SDK_INT >= 29 && !NovaApp.instance.isTv &&
        runCatching { android.provider.Settings.Secure.getInt(contentResolver, "navigation_mode", 0) == 2 }.getOrDefault(false)
